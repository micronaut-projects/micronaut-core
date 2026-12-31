/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.http.client;

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.ByteBodyHttpResponseWrapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.BodyElements;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The decoding of a streamed body once the client filters ran, with the headers they left, e.g. a
 * corrected {@code Content-Type}. A filter that reads the elements itself starts the decoding
 * with the headers the response has at that point.
 *
 * @param <T> The type of the decoded body, e.g. {@link BodyElements}
 * @since 5.4.0
 */
@Internal
final class DeferredDecoding<T> {

    private final ByteBodyHttpResponse<?> received;
    private final Function<ByteBodyHttpResponse<?>, HttpResponse<T>> decoder;
    private final Consumer<HttpResponse<T>> close;
    private final BodyType<T> type;
    /**
     * The body the filters see until the body is decoded.
     */
    private final T deferred;
    /**
     * The response with the status and the headers to decode with.
     */
    private HttpResponse<?> response;
    private @Nullable HttpResponse<T> decoded;
    private @Nullable Throwable failure;
    /**
     * A reader took the decoded body over, and releases it.
     */
    private boolean taken;
    private boolean closed;

    /**
     * @param received The received response, whose bytes this takes over
     * @param decoder  Decodes the bytes of a response, which it takes over
     * @param close    Closes a decoded response that nobody takes
     * @param type     The type of the body
     */
    DeferredDecoding(ByteBodyHttpResponse<?> received,
                     Function<ByteBodyHttpResponse<?>, HttpResponse<T>> decoder,
                     Consumer<HttpResponse<T>> close,
                     BodyType<T> type) {
        this.received = received;
        this.response = received;
        this.decoder = decoder;
        this.close = close;
        this.type = type;
        this.deferred = type.defer(this);
    }

    /**
     * @return The response the filters see. The body is decoded with the headers of its mutable
     * copy, once there is one
     */
    HttpResponse<T> deferredResponse() {
        return new ElementResponse<>(received, deferred, this::close) {
            @Override
            public MutableHttpResponse<?> toMutableResponse() {
                MutableHttpResponse<?> mutable = super.toMutableResponse();
                decodeWith(mutable);
                return mutable;
            }
        };
    }

    /**
     * The filters ran.
     *
     * @param filtered The response after the filters
     * @return The response with the decoded body, or with the body a filter replaced it with
     */
    HttpResponse<T> filteredResponse(HttpResponse<T> filtered) {
        decodeWith(filtered);
        T body = Objects.requireNonNull(filtered.body(), "The response has no body");
        if (body == deferred) {
            return new ElementResponse<>(filtered, body(), this::close);
        }
        // the replacement may wrap the deferred body, which is decoded when it is read, or not:
        // then it is released with the replacement
        return new ElementResponse<>(filtered, type.releasing(body, this::close), () -> {
            if (body instanceof BodyElements<?> elements) {
                elements.close();
            }
            close();
        });
    }

    private synchronized void decodeWith(HttpResponse<?> changed) {
        response = changed;
    }

    /**
     * Decode the body, unless it was decoded already.
     *
     * @return The decoded body
     */
    private synchronized T body() {
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        HttpResponse<T> result = decoded;
        if (result == null) {
            if (closed) {
                throw new IllegalStateException("The response was closed");
            }
            ByteBodyHttpResponse<?> bytes = ByteBodyHttpResponseWrapper.wrap(response, received.byteBody().move());
            try {
                result = decoder.apply(bytes);
            } catch (RuntimeException e) {
                failure = e;
                bytes.close();
                throw e;
            }
            decoded = result;
        }
        return Objects.requireNonNull(result.body(), "The response has no body");
    }

    /**
     * @return The decoded body for a reader that releases it
     */
    private synchronized T take() {
        T body = body();
        taken = true;
        return body;
    }

    private synchronized @Nullable T decodedBody() {
        return decoded == null ? null : decoded.body();
    }

    /**
     * @return Why the body will not be decoded, or {@code null} if it was, or still can be
     */
    private synchronized @Nullable Throwable failure() {
        if (failure == null && closed && decoded == null) {
            failure = new CancellationException("The response was closed");
        }
        return failure;
    }

    private synchronized boolean isClosed() {
        return closed;
    }

    /**
     * Release the bytes, or the decoded body, when nobody takes the response.
     */
    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (decoded == null) {
            received.close();
        } else if (!taken) {
            close.accept(decoded);
        }
    }

    /**
     * How a type of body is deferred.
     *
     * @param <T> The type of the body
     */
    interface BodyType<T> {

        /**
         * @param decoding The decoding
         * @return The body that decodes when it is read
         */
        T defer(DeferredDecoding<T> decoding);

        /**
         * @param replacement The body a filter replaced the deferred body with
         * @param release     Releases the deferred body
         * @return The replacement, which releases the deferred body once it ended
         */
        T releasing(T replacement, Runnable release);
    }

    /**
     * The elements of a body, pulled one at a time.
     *
     * @param <E> The type of an element
     */
    static final class ElementsType<E> implements BodyType<BodyElements<E>> {
        @Override
        public BodyElements<E> defer(DeferredDecoding<BodyElements<E>> decoding) {
            return new DeferredElements<>(decoding);
        }

        @Override
        public BodyElements<E> releasing(BodyElements<E> replacement, Runnable release) {
            return new ReplacedElements<>(replacement, release);
        }
    }

    /**
     * The publisher of the elements of a body.
     *
     * @param <E> The type of an element
     */
    static final class PublisherType<E> implements BodyType<Publisher<? extends E>> {
        @Override
        public Publisher<? extends E> defer(DeferredDecoding<Publisher<? extends E>> decoding) {
            return Flux.defer(decoding::take);
        }

        @Override
        public Publisher<? extends E> releasing(Publisher<? extends E> replacement, Runnable release) {
            return Flux.from(replacement).doFinally(signal -> release.run());
        }
    }

    /**
     * @param decoding The decoding of the elements
     * @param <E>      The type of an element
     */
    private record DeferredElements<E>(DeferredDecoding<BodyElements<E>> decoding) implements BodyElements<E> {
        @Override
        public CompletionStage<Optional<E>> next() {
            BodyElements<E> elements;
            try {
                elements = decoding.body();
            } catch (RuntimeException e) {
                checkClosed(e);
                return CompletableFuture.failedStage(e);
            }
            return elements.next();
        }

        @Override
        public CompletionStage<Void> forEach(Function<? super E, ? extends CompletionStage<?>> consumer) {
            Objects.requireNonNull(consumer, "consumer");
            BodyElements<E> elements;
            try {
                elements = decoding.body();
            } catch (RuntimeException e) {
                checkClosed(e);
                close();
                return CompletableFuture.failedStage(e);
            }
            return elements.forEach(consumer);
        }

        /**
         * An operation on closed elements throws at once, also when the decoding failed before.
         */
        private void checkClosed(@Nullable Throwable cause) {
            if (decoding.isClosed()) {
                throw new IllegalStateException("The elements were closed", cause);
            }
        }

        @Override
        public @Nullable E poll() {
            BodyElements<E> elements = decoding.decodedBody();
            if (elements == null) {
                checkClosed(null);
                return null;
            }
            return elements.poll();
        }

        @Override
        public State state() {
            BodyElements<E> elements = decoding.decodedBody();
            if (elements != null) {
                return elements.state();
            }
            return decoding.failure() == null ? State.PENDING : State.FAILED;
        }

        @Override
        public @Nullable Throwable failure() {
            BodyElements<E> elements = decoding.decodedBody();
            return elements == null ? decoding.failure() : elements.failure();
        }

        @Override
        public CompletionStage<Void> closeAsync() {
            BodyElements<E> elements = decoding.decodedBody();
            return elements == null ? BodyElements.super.closeAsync() : elements.closeAsync();
        }

        @Override
        public void close() {
            decoding.close();
        }
    }

    /**
     * The elements a filter replaced the deferred ones with. They release the deferred ones once
     * they ended, failed or were closed. The replacement may wrap the deferred elements, which
     * can't be read after that, so the end is remembered here.
     *
     * @param <E> The type of an element
     */
    private static final class ReplacedElements<E> implements BodyElements<E> {
        private final BodyElements<E> elements;
        private final Runnable release;
        /**
         * {@link State#COMPLETED} or {@link State#FAILED} once the elements ended.
         */
        private @Nullable State end;
        private @Nullable Throwable failure;
        private boolean closed;

        /**
         * @param elements The replacement
         * @param release  Releases the deferred elements, more than one call has no effect
         */
        ReplacedElements(BodyElements<E> elements, Runnable release) {
            this.elements = elements;
            this.release = release;
        }

        @Override
        public CompletionStage<Optional<E>> next() {
            synchronized (this) {
                checkClosed();
                if (end != null) {
                    return failure == null ? CompletableFuture.completedStage(Optional.empty()) : CompletableFuture.failedStage(failure);
                }
            }
            CompletableFuture<Optional<E>> result = new CompletableFuture<>();
            elements.next().whenComplete((element, error) -> {
                // released before the caller sees the end
                if (error != null) {
                    Throwable cause = unwrap(error);
                    ended(State.FAILED, cause);
                    result.completeExceptionally(cause);
                } else {
                    // no optional is the end too
                    Optional<E> present = Objects.requireNonNullElse(element, Optional.empty());
                    if (present.isEmpty()) {
                        ended(State.COMPLETED, null);
                    }
                    result.complete(present);
                }
            });
            return result;
        }

        @Override
        public @Nullable E poll() {
            synchronized (this) {
                checkClosed();
                if (end != null) {
                    return null;
                }
            }
            E element = elements.poll();
            // the last element may be polled, without a read of the end
            State state = elements.state();
            if (state == State.COMPLETED || state == State.FAILED) {
                ended(state, elements.failure());
            }
            return element;
        }

        @Override
        public CompletionStage<Void> forEach(Function<? super E, ? extends CompletionStage<?>> consumer) {
            Objects.requireNonNull(consumer, "consumer");
            Throwable failed;
            synchronized (this) {
                checkClosed();
                if (end == State.COMPLETED) {
                    return CompletableFuture.completedStage(null);
                }
                failed = failure;
            }
            if (failed != null) {
                close();
                return CompletableFuture.failedStage(failed);
            }
            CompletableFuture<Void> result = new CompletableFuture<>();
            elements.forEach(consumer).whenComplete((ignored, error) -> {
                if (error != null) {
                    // the elements closed themselves
                    Throwable cause = unwrap(error);
                    synchronized (this) {
                        closed = true;
                    }
                    ended(State.FAILED, cause);
                    result.completeExceptionally(cause);
                } else {
                    ended(State.COMPLETED, null);
                    result.complete(null);
                }
            });
            return result;
        }

        @Override
        public State state() {
            synchronized (this) {
                if (end != null) {
                    return end;
                }
            }
            return elements.state();
        }

        @Override
        public @Nullable Throwable failure() {
            synchronized (this) {
                if (end != null) {
                    return failure;
                }
            }
            return elements.failure();
        }

        @Override
        public CompletionStage<Void> closeAsync() {
            synchronized (this) {
                closed = true;
            }
            CompletionStage<Void> closing;
            try {
                closing = elements.closeAsync();
            } catch (RuntimeException | Error e) {
                release.run();
                throw e;
            }
            return closing.whenComplete((ignored, error) -> release.run());
        }

        @Override
        public void close() {
            synchronized (this) {
                closed = true;
            }
            try {
                elements.close();
            } finally {
                release.run();
            }
        }

        private void ended(State state, @Nullable Throwable cause) {
            synchronized (this) {
                if (end == null) {
                    end = state;
                    failure = cause;
                }
            }
            release.run();
        }

        private void checkClosed() {
            if (closed) {
                throw new IllegalStateException("The elements were closed");
            }
        }

        private static Throwable unwrap(Throwable error) {
            return error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        }
    }
}
