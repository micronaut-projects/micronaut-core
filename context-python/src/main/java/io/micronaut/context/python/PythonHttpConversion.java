/*
 * Copyright 2017-2025 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.python;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.sse.Event;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Conversion of Python return values that are HTTP responses or reactive publishers.
 *
 * @since 5.2.0
 */
@Internal
public final class PythonHttpConversion {

    private static final boolean REACTOR_AVAILABLE = ClassUtils.isPresent("reactor.core.publisher.Mono", PythonHttpConversion.class.getClassLoader());
    /**
     * The attribute holding the {@link StreamedBody} of a streamed response: a published response is
     * emitted again on each subscription, and its converted body must not be wrapped once more.
     */
    private static final String STREAMED_BODY_ATTRIBUTE = PythonHttpConversion.class.getName() + ".streamed-body";
    private static final String SERVED_STREAMED_BODY_ATTRIBUTE = PythonHttpConversion.class.getName() + ".served-streamed-body";
    /**
     * The locks making the conversion of the streamed body of a response happen once, striped by
     * response; none is held while Python code runs.
     */
    private static final ReentrantLock[] STREAMED_BODY_LOCKS = new ReentrantLock[64];

    static {
        for (int i = 0; i < STREAMED_BODY_LOCKS.length; i++) {
            STREAMED_BODY_LOCKS[i] = new ReentrantLock();
        }
    }

    private PythonHttpConversion() {
    }

    /**
     * Convert a GraalPy-created {@link HttpResponse} and its response body to the declared Java body type.
     *
     * @param value The source polyglot response
     * @param bodyType The declared response body type
     * @param <T> The response body type
     * @return The converted response, or {@code null} when the value is not an {@link HttpResponse}
     */
    @SuppressWarnings({"unchecked", "NullAway"})
    public static <T> @Nullable HttpResponse<T> convertHttpResponse(Value value, Class<T> bodyType) {
        HttpResponse<?> response = PythonConversion.convertValue(value, HttpResponse.class);
        if (response == null) {
            return null;
        }
        return convertHttpResponse(response, bodyType);
    }

    /**
     * Convert each item emitted by a Python-returned publisher to the declared Java item type. The
     * items of a publisher that already holds them ({@code Flux.just}, {@code Mono.just},
     * {@code Flux.fromArray}, {@code Publishers.just}) are converted now, while the call holds the
     * Python context; those of any other publisher are converted as they are emitted.
     *
     * @param publisher The source publisher
     * @param itemType The declared publisher item type
     * @param <T> The item type
     * @return The converted publisher
     */
    @SuppressWarnings("unchecked")
    public static <T> Publisher<T> convertPublisher(Publisher<?> publisher, Class<T> itemType) {
        Publisher<Object> items = (Publisher<Object>) publisher;
        Function<Object, @Nullable T> mapper = item -> convertPublishedValue(item, itemType);
        // the items a publisher already holds are copied now, while the call holds the Python context
        Publisher<T> copied = PythonPublishers.mapKnownItems(items, mapper);
        if (copied == null) {
            return PythonPublishers.map(items, mapper);
        }
        if (HttpResponse.class.isAssignableFrom(itemType)) {
            // the publisher holds the converted responses and emits them to every subscriber, and the server
            // changes the response it serves (it writes the value of a single publisher body onto it): each
            // subscription is emitted copies of its own, carrying the converted bodies
            return PythonPublishers.map(copied, item -> itemType.cast(copyOfResponse(item, itemType)));
        }
        return copied;
    }

    /**
     * A copy of a response for one subscription, when the server would write over the response it serves:
     * one with a publisher body. A response owning a byte body is emitted as it is, as a copy would lose
     * the bytes and leave them unclosed, and so is a response whose copy is not of the declared item type.
     */
    private static @Nullable Object copyOfResponse(Object item, Class<?> itemType) {
        if (item instanceof MutableHttpResponse<?> response && restoreServedStreamedBody(response)) {
            // a response of a type of its own, onto which the server wrote the value of its streamed body:
            // converted again, its streamed body runs again for this subscription
            return convertPublishedValue(response, itemType);
        }
        if (item instanceof MutableHttpResponse<?> response
            && !(item instanceof ByteBodyHttpResponse<?>)
            && response.getBody().orElse(null) instanceof Publisher<?> body) {
            MutableHttpResponse<?> copy = adaptedResponse(response, body);
            if (itemType.isInstance(copy)) {
                return copy;
            }
        }
        return item;
    }

    /**
     * Convert publisher items with a generated wrapper converter. A generated converter preserves
     * the concrete Python wrapper type after the publisher crosses the reactive boundary.
     *
     * @param publisher The source publisher
     * @param converter The generated item converter
     * @param <T> The item type
     * @return The converted publisher
     */
    @SuppressWarnings("unchecked")
    public static <T> Publisher<T> convertPublisher(Publisher<?> publisher, PolyglotValueConverter<T> converter) {
        return PythonPublishers.map((Publisher<Object>) publisher, item -> {
            if (item == null) {
                return null;
            }
            if (item instanceof Value value) {
                return converter.convert(value);
            }
            if (item instanceof ValueCoercible valueCoercible) {
                return converter.convert(valueCoercible.asPolyglotValue());
            }
            return (T) item;
        });
    }

    /**
     * Convert a GraalPy Value representing a publisher to a typed Java publisher.
     *
     * @param value The source polyglot publisher
     * @param itemType The declared publisher item type
     * @param <T> The item type
     * @return The converted publisher
     */
    public static <T> @Nullable Publisher<T> convertPublisher(Value value, Class<T> itemType) {
        Publisher<?> publisher = PythonConversion.convertValue(value, Publisher.class);
        if (publisher == null) {
            return null;
        }
        return convertPublisher(publisher, itemType);
    }

    /**
     * Convert a GraalPy publisher with a generated item converter.
     *
     * @param value The source polyglot publisher
     * @param converter The generated item converter
     * @param <T> The item type
     * @return The converted publisher
     */
    public static <T> @Nullable Publisher<T> convertPublisher(Value value, PolyglotValueConverter<T> converter) {
        Publisher<?> publisher = PythonConversion.convertValue(value, Publisher.class);
        if (publisher == null) {
            return null;
        }
        return convertPublisher(publisher, converter);
    }

    /**
     * Convert a GraalPy value representing a publisher to the reactive type a method declares: the
     * items are converted to the declared item type and the publisher is then adapted to the declared
     * type ({@code Mono}, {@code Flux}, a {@code CompletionStage} or any reactive type the conversion
     * service knows), so a Python body may return a {@code Flux} where the Java signature says
     * {@code Mono}, or a {@code Mono} where it says {@code CompletableFuture}.
     *
     * @param value The source polyglot publisher
     * @param itemType The declared publisher item type
     * @param targetType The declared reactive return type
     * @param <T> The item type
     * @param <P> The reactive type
     * @return The converted publisher, or {@code null} for {@code None}
     */
    public static <T, P> @Nullable P convertPublisher(Value value, Class<T> itemType, Class<P> targetType) {
        return convertReactive(convertPublisher(value, itemType), targetType);
    }

    /**
     * Convert a GraalPy publisher with a generated item converter to the reactive type a method declares.
     *
     * @param value The source polyglot publisher
     * @param converter The generated item converter
     * @param targetType The declared reactive return type
     * @param <T> The item type
     * @param <P> The reactive type
     * @return The converted publisher, or {@code null} for {@code None}
     * @see #convertPublisher(Value, Class, Class)
     */
    public static <T, P> @Nullable P convertPublisher(Value value, PolyglotValueConverter<T> converter, Class<P> targetType) {
        return convertReactive(convertPublisher(value, converter), targetType);
    }

    /**
     * Convert the value a Python method returned to the reactive type its signature declares: a
     * host {@link Publisher} or {@link CompletionStage} of another type (a Reactor {@code Mono}
     * returned by a method implementing a {@code CompletableFuture} declaration without a return
     * annotation) is adapted as by {@link #convertReactive(Object, Class)}; any other value is
     * converted as by {@link PythonConversion#convertValue(Value, Class)}.
     *
     * @param value The polyglot value the Python method returned
     * @param targetType The declared reactive return type
     * @param <P> The reactive type
     * @return The converted value, or {@code null} for {@code None}
     * @throws IllegalArgumentException When a reactive value cannot be adapted to the declared type
     */
    public static <P> @Nullable P convertReactiveValue(Value value, Class<P> targetType) {
        if (value.isHostObject()) {
            Object hostObject = value.asHostObject();
            if (hostObject instanceof Publisher<?> || hostObject instanceof CompletionStage<?>) {
                return convertReactive(hostObject, targetType);
            }
        }
        return PythonConversion.convertValue(value, targetType);
    }

    /**
     * Adapt a reactive value (a {@link Publisher} or a {@link CompletionStage}) to the reactive type a
     * method declares. A value that already is of the declared type is returned as is; a publisher is
     * otherwise wrapped as {@code Mono.from}/{@code Flux.from} when Reactor is present, completed into
     * a future when a {@link CompletionStage} is declared, and converted through the shared
     * {@link ConversionService} for any other reactive type; a stage is adapted through the publisher
     * it completes.
     *
     * @param source The publisher or completion stage
     * @param targetType The declared reactive return type
     * @param <P> The reactive type
     * @return The adapted value, or {@code null} for a {@code null} source
     * @throws IllegalArgumentException When the value cannot be adapted to the declared type
     */
    @SuppressWarnings("unchecked")
    public static <P> @Nullable P convertReactive(@Nullable Object source, Class<P> targetType) {
        if (source == null || targetType.isInstance(source)) {
            return (P) source;
        }
        boolean futureTarget = CompletionStage.class.isAssignableFrom(targetType) && targetType.isAssignableFrom(CompletableFuture.class);
        Object reactive = source;
        if (reactive instanceof CompletionStage<?> stage) {
            if (futureTarget) {
                return targetType.cast(stage.toCompletableFuture());
            }
            reactive = Publishers.fromCompletableFuture(stage.toCompletableFuture());
        }
        if (reactive instanceof Publisher<?> publisher) {
            if (targetType.isInstance(publisher)) {
                return targetType.cast(publisher);
            }
            if (futureTarget) {
                return targetType.cast(PythonCoercion.scalarFuture(publisher));
            }
            if (REACTOR_AVAILABLE) {
                P reactor = Reactor.adapt(publisher, targetType);
                if (reactor != null) {
                    return reactor;
                }
            }
            return Publishers.convertPublisher(ConversionService.SHARED, publisher, targetType);
        }
        throw new IllegalArgumentException("Cannot convert value [" + source + "] of type [" + source.getClass().getName() + "] to reactive type [" + targetType.getName() + "]");
    }

    /**
     * Convert a response body to the declared Java body type.
     *
     * @param response The source response
     * @param bodyType The declared response body type
     * @param <T> The response body type
     * @return The converted response
     * @throws IllegalArgumentException When the body does not convert to the declared body type
     */
    @SuppressWarnings("unchecked")
    public static <T> HttpResponse<T> convertHttpResponse(HttpResponse<?> response, Class<T> bodyType) {
        Optional<?> body = response.getBody();
        if (body.isEmpty()) {
            return (HttpResponse<T>) response;
        }
        if (response instanceof ByteBodyHttpResponse<?> bytes && bytes.hasByteBody()) {
            // a response still owning its encoded bytes sends them: writing its object body back would close them,
            // so its object body is the declared type as it is, or the response is refused
            Object objectBody = body.get();
            if (Object.class.equals(bodyType) || bodyType.isInstance(objectBody)) {
                return (HttpResponse<T>) response;
            }
            throw new IllegalArgumentException("Cannot convert the body of type [" + objectBody.getClass().getName()
                + "] of a response sending its encoded bytes to the declared body type [" + bodyType.getName() + "]");
        }
        Object rawBody = body.get();
        if (rawBody == null) {
            return (HttpResponse<T>) response;
        }
        if (response instanceof MutableHttpResponse<?> mutableResponse) {
            // the items of a body converted by an earlier caller are converted already: each caller adapts
            // the converted source, never the narrower body another caller was given
            StreamedBody streamedBody = findStreamedBody(mutableResponse, rawBody);
            if (rawBody instanceof Publisher<?> publisher && isStreamedBodyType(bodyType)) {
                return (HttpResponse<T>) convertStreamedResponse(mutableResponse, publisher, streamedBody, bodyType);
            }
            T convertedBody = convertResponseBody(streamedBody != null ? streamedBody.source() : rawBody, bodyType);
            if (convertedBody == null) {
                return (HttpResponse<T>) response;
            }
            return mutableResponse.body(convertedBody);
        }
        if (Object.class.equals(bodyType) || bodyType.isInstance(rawBody) && !PythonConversion.isGuestView(rawBody)) {
            return (HttpResponse<T>) response;
        }
        // a read-only response (a wrapper) whose body is not the declared type: a copy carries the converted
        // body, as handing the response out as the declared type would fail only when its body is read
        T convertedBody = convertResponseBody(rawBody, bodyType);
        if (convertedBody == null) {
            throw new IllegalArgumentException("Cannot convert the response body of type [" + rawBody.getClass().getName()
                + "] to the declared body type [" + bodyType.getName() + "]");
        }
        return response.toMutableResponse().body(convertedBody);
    }

    /**
     * Convert a response whose body is streamed. Its items reach the encoder as the elements of a
     * publisher route do, and the item type the route declares is erased, so they are converted as
     * items of Object; a body of Object is the body of a response a publisher emitted, found to be
     * streamed only now. The items are mapped once and adapted once for each declared type, and each
     * caller is given a fresh copy of the response carrying the adapted body: a published or shared
     * response is converted again for each subscription or request, and the server changes the response
     * it serves (it writes the value of a single publisher onto it), so a response given to one caller
     * is never given to another. The copy is made now: a change the route makes to the response after
     * returning it does not reach the copy that is served.
     *
     * @param response The response
     * @param body The streamed body of the response
     * @param streamedBody The conversion of the body made earlier, if any
     * @param bodyType The declared body type, Object or a publisher type
     * @return The response carrying the body adapted to the declared type
     */
    @SuppressWarnings("ReferenceEquality") // the same body, not an equal one
    private static MutableHttpResponse<?> convertStreamedResponse(MutableHttpResponse<?> response, Publisher<?> body,
                                                                  @Nullable StreamedBody streamedBody, Class<?> bodyType) {
        StreamedBody converted = streamedBody != null ? streamedBody : createStreamedBody(response, body);
        if (converted.body() == body) {
            return adaptedResponse(response, adaptedBodyOf(response, converted, bodyType));
        }
        // a response adapted earlier, given to its caller and handed back, as a route holding it does: a fresh
        // copy again, carrying its body when that is of the declared type, as the server changes what it serves
        return adaptedResponse(response, bodyType.isInstance(body) ? body : adaptedBodyOf(response, converted, bodyType));
    }

    /**
     * The conversion of the streamed body of a response, made once whichever caller comes first. The
     * items of a publisher that already holds them are copied first, outside the lock, because the copy
     * runs Python code and a thread waiting for the lock may hold the Python context; another publisher
     * is only wrapped, which runs no Python code, under the lock.
     *
     * @param response The response
     * @param body Its streamed body
     * @return The conversion every caller of the response shares
     */
    private static StreamedBody createStreamedBody(MutableHttpResponse<?> response, Publisher<?> body) {
        @SuppressWarnings("unchecked")
        Publisher<Object> items = (Publisher<Object>) body;
        // the value the body emitted last: the server writes it onto a response it cannot be given a copy of. It is
        // held weakly: the response the server wrote it onto holds it as long as it may need to be recognised
        AtomicReference<@Nullable WeakReference<Object>> lastEmitted = new AtomicReference<>();
        Function<Object, @Nullable Object> mapper = item -> {
            Object converted = convertPublishedValue(item, Object.class);
            lastEmitted.set(converted == null ? null : new WeakReference<>(converted));
            return converted;
        };
        Publisher<Object> copied = PythonPublishers.mapKnownItems(items, mapper);
        ReentrantLock lock = streamedBodyLock(response);
        lock.lock();
        try {
            StreamedBody existing = streamedBodyAttribute(response, body);
            if (existing != null) {
                return existing;
            }
            Publisher<?> source = copied != null ? copied : PythonPublishers.map(items, mapper);
            StreamedBody created = new StreamedBody(body, source, new ConcurrentHashMap<>(), lastEmitted);
            response.setAttribute(STREAMED_BODY_ATTRIBUTE, created);
            return created;
        } finally {
            lock.unlock();
        }
    }

    /**
     * The converted items adapted to a declared body type, made once whichever caller comes first;
     * made under the lock of the response, as adapting a publisher runs no Python code.
     *
     * @param response The response
     * @param streamedBody The conversion of its streamed body
     * @param bodyType The declared body type
     * @return The body every caller declaring the type receives
     */
    private static Object adaptedBodyOf(MutableHttpResponse<?> response, StreamedBody streamedBody, Class<?> bodyType) {
        Map<Class<?>, Object> adaptedBodies = streamedBody.adaptedBodies();
        ReentrantLock lock = streamedBodyLock(response);
        lock.lock();
        try {
            Object existing = adaptedBodies.get(bodyType);
            if (existing != null) {
                return existing;
            }
            // the source is a publisher, so it adapts to a value
            Object adapted = Objects.requireNonNull(convertReactive(streamedBody.source(), bodyType));
            adaptedBodies.put(bodyType, adapted);
            return adapted;
        } finally {
            lock.unlock();
        }
    }

    private static @Nullable StreamedBody findStreamedBody(MutableHttpResponse<?> response, Object body) {
        ReentrantLock lock = streamedBodyLock(response);
        lock.lock();
        try {
            return streamedBodyAttribute(response, body);
        } finally {
            lock.unlock();
        }
    }

    private static @Nullable StreamedBody streamedBodyAttribute(MutableHttpResponse<?> response, Object body) {
        return response.getAttribute(STREAMED_BODY_ATTRIBUTE, StreamedBody.class)
            .filter(streamed -> streamed.owns(body))
            .orElse(null);
    }

    /**
     * Marks a response of a type of its own as carrying its converted streamed body itself: no copy of its
     * type can be made, so the server writes the value of a single publisher onto the response itself.
     *
     * @param response The response
     */
    private static void markServedStreamedBody(MutableHttpResponse<?> response) {
        ReentrantLock lock = streamedBodyLock(response);
        lock.lock();
        try {
            response.getAttribute(STREAMED_BODY_ATTRIBUTE, StreamedBody.class)
                .ifPresent(streamed -> response.setAttribute(SERVED_STREAMED_BODY_ATTRIBUTE, streamed));
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives a response that carried its converted streamed body itself its streamed body back, when the
     * server replaced it by the value the body emitted: the response is emitted again, by the publisher that
     * held it or by one the route returns it in afresh, and the body is to run again for that subscription.
     * A body the route set or cleared in the meantime is not the value the body emitted: it is served, and the
     * mark is dropped.
     *
     * @param response The response
     * @return Whether the response was given its streamed body back
     */
    @SuppressWarnings("ReferenceEquality") // the value the server wrote, not an equal one
    private static boolean restoreServedStreamedBody(MutableHttpResponse<?> response) {
        ReentrantLock lock = streamedBodyLock(response);
        lock.lock();
        try {
            StreamedBody served = response.getAttribute(SERVED_STREAMED_BODY_ATTRIBUTE, StreamedBody.class).orElse(null);
            if (served == null) {
                return false;
            }
            // a body the route cleared stays cleared: the server serves an empty publisher with a response of its own
            Object current = response.getBody().orElse(null);
            if (current != null && current == served.lastEmittedValue()) {
                response.body(served.body());
                return true;
            }
            if (current == null || !served.owns(current)) {
                response.removeAttribute(SERVED_STREAMED_BODY_ATTRIBUTE, StreamedBody.class);
            }
            return false;
        } finally {
            lock.unlock();
        }
    }

    private static ReentrantLock streamedBodyLock(HttpResponse<?> response) {
        return STREAMED_BODY_LOCKS[System.identityHashCode(response) & (STREAMED_BODY_LOCKS.length - 1)];
    }

    /**
     * A fresh copy of the response carrying the adapted body: its status and reason, its cookies, its
     * headers (the content type, character encoding, locale and every Set-Cookie header among them,
     * each once), its attributes (the route metadata among them) and its body writer. A change made to
     * the response after the copy does not reach it.
     *
     * @param response The response
     * @param body The converted items adapted to the declared type
     * @return The copy
     */
    @SuppressWarnings("unchecked")
    private static MutableHttpResponse<?> adaptedResponse(MutableHttpResponse<?> response, @Nullable Object body) {
        MutableHttpResponse<Object> copy = HttpResponse.status(response.code(), response.reason());
        Set<Cookie> cookies = cookiesOf(response);
        if (!cookies.isEmpty()) {
            // a response that keeps its cookies beside its headers (SimpleHttpResponse) gets them first; the
            // Set-Cookie headers this writes are replaced by those of the response, which may hold raw ones
            copy.cookies(cookies);
            copy.getHeaders().remove(HttpHeaders.SET_COOKIE);
        }
        response.getHeaders().forEach((name, values) -> values.forEach(value -> copy.header(name, value)));
        copy.getAttributes().putAll(response.getAttributes());
        response.getBodyWriter().ifPresent(writer -> copy.bodyWriter((MessageBodyWriter<Object>) writer));
        return body == null ? copy : copy.body(body);
    }

    private static Set<Cookie> cookiesOf(HttpResponse<?> response) {
        try {
            return response.getCookies().getAll();
        } catch (UnsupportedOperationException e) {
            // a response type without cookies
            return Set.of();
        }
    }

    private static boolean isStreamedBodyType(Class<?> bodyType) {
        return Object.class.equals(bodyType) || Publisher.class.isAssignableFrom(bodyType);
    }

    private static <T> @Nullable T convertPublishedValue(@Nullable Object item, Class<T> itemType) {
        if (item == null) {
            return null;
        }
        if (item instanceof Event<?> event && itemType.isAssignableFrom(Event.class)) {
            // the data is read by the event stream encoder later, as a response body is
            Object data = PythonConversion.convertObjectResponseBody(event.getData());
            return itemType.cast(data == null || data == event.getData() ? event : Event.of(event, data));
        }
        if (item instanceof HttpResponse<?> response && HttpResponse.class.isAssignableFrom(itemType)) {
            // a Java response is already of the item type, but its body may still be a view of a Python value
            if (response instanceof MutableHttpResponse<?> mutable) {
                restoreServedStreamedBody(mutable);
            }
            HttpResponse<?> converted = convertHttpResponse(response, Object.class);
            Object convertedBody = converted.getBody().orElse(null);
            if (!itemType.isInstance(converted) && convertedBody != null && response instanceof MutableHttpResponse<?> mutable) {
                // a response type of its own, which the copy carrying a streamed body is not: the response
                // carries the converted body itself, and is given its streamed body back when emitted again
                markServedStreamedBody(mutable);
                return itemType.cast(mutable.body(convertedBody));
            }
            return itemType.cast(converted);
        }
        if (item instanceof Value && Object.class.equals(itemType)) {
            // an item a Python publisher emitted, which would otherwise reach the encoder as it is
            return itemType.cast(PythonConversion.convertObjectResponseBody(item));
        }
        if (PythonConversion.isGuestView(item)) {
            Object copy = PythonConversion.convertObjectResponseBody(item);
            if (itemType.isInstance(copy)) {
                return itemType.cast(copy);
            }
            return PythonConversion.convertValue(Value.asValue(item), itemType);
        }
        if (itemType.isInstance(item)) {
            return itemType.cast(item);
        }
        if (item instanceof Value value) {
            return PythonConversion.convertValue(value, itemType);
        }
        try {
            return PythonConversion.convertValue(Value.asValue(item), itemType);
        } catch (ClassCastException | IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            return itemType.cast(item);
        }
    }

    private static <T> @Nullable T convertResponseBody(Object rawBody, Class<T> bodyType) {
        if (Object.class.equals(bodyType)) {
            @SuppressWarnings("unchecked")
            T converted = (T) PythonConversion.convertObjectResponseBody(rawBody);
            return converted;
        }
        if (PythonConversion.isGuestView(rawBody)) {
            // a dict passed to HttpResponse.ok is a view of the Python object; a copy is serialised
            Object copy = PythonConversion.convertObjectResponseBody(rawBody);
            if (bodyType.isInstance(copy)) {
                return bodyType.cast(copy);
            }
        } else if (bodyType.isInstance(rawBody)) {
            return bodyType.cast(rawBody);
        }
        if (rawBody instanceof ProxyObject proxyObject && proxyObject.hasMember(ValueCoercible.HOST_OBJECT_MEMBER)) {
            T converted = PythonConversion.convertValueCoercibleProxy(proxyObject, bodyType);
            if (converted != null) {
                return converted;
            }
        }
        Value bodyValue = rawBody instanceof Value value ? value : Value.asValue(rawBody);
        try {
            return PythonConversion.convertValue(bodyValue, bodyType);
        } catch (ClassCastException | IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
            // serving the unconverted body would answer a declared HttpResponse[Book] with whatever
            // Python put in it, a dict of any shape, as if it were a Book
            throw new IllegalArgumentException("Cannot convert the response body of type [" + rawBody.getClass().getName()
                + "] to the declared body type [" + bodyType.getName() + "]: " + e.getMessage(), e);
        }
    }

    /**
     * The conversion of the streamed body of a response.
     *
     * @param body The streamed body of the response, as Python gave it
     * @param source The publisher of converted items, copied while the call holds the Python context
     * @param adaptedBodies The source adapted to each declared body type
     * @param lastEmitted The value the body emitted last, held weakly
     */
    private record StreamedBody(Publisher<?> body, Publisher<?> source, Map<Class<?>, Object> adaptedBodies,
                                AtomicReference<@Nullable WeakReference<Object>> lastEmitted) {

        @Nullable Object lastEmittedValue() {
            WeakReference<Object> reference = lastEmitted.get();
            return reference == null ? null : reference.get();
        }

        /**
         * Whether a body is the streamed body or one of its adapted bodies.
         *
         * @param candidate The body of a response
         * @return Whether it is the streamed body or one of its adapted bodies
         */
        @SuppressWarnings("ReferenceEquality") // the same body, not an equal one
        boolean owns(Object candidate) {
            if (candidate == body) {
                return true;
            }
            for (Object adapted : adaptedBodies.values()) {
                if (adapted == candidate) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Reactor adaptation, only touched when Reactor is on the class path.
     */
    private static final class Reactor {

        private Reactor() {
        }

        @SuppressWarnings("unchecked")
        static <P> @Nullable P adapt(Publisher<?> publisher, Class<P> targetType) {
            if (targetType.isAssignableFrom(Mono.class)) {
                return (P) Mono.from(publisher);
            }
            if (targetType.isAssignableFrom(Flux.class)) {
                return (P) Flux.from(publisher);
            }
            return null;
        }
    }
}
