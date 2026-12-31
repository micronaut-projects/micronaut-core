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
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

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

    /**
     * Read the body, decoding it first unless it was decoded already.
     *
     * @param operation Reads the decoded body
     * @param failed    The result when the body can't be decoded
     * @param <R>       The type of the result
     * @return The result
     */
    private <R> R read(Function<T, R> operation, Function<RuntimeException, R> failed) {
        T body;
        try {
            body = body();
        } catch (RuntimeException e) {
            return failed.apply(e);
        }
        return operation.apply(body);
    }

    /**
     * Look at the body without decoding it.
     *
     * @param operation The operation on the decoded body
     * @param other     The result when the body was not decoded
     * @param <R>       The type of the result
     * @return The result
     */
    private <R extends @Nullable Object> R ifDecoded(Function<T, R> operation, Supplier<R> other) {
        T body;
        synchronized (this) {
            body = decoded == null ? null : decoded.body();
        }
        return body == null ? other.get() : operation.apply(body);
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
         * @param release     Releases the deferred body, more than one call has no effect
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
            // the replacement may wrap the deferred elements, which can't be read once they were
            // released: the elements returned here remember the end, and enforce the rules
            return BodyElements.ofAsync(() -> {
                CompletionStage<Optional<E>> next;
                try {
                    next = replacement.next();
                } catch (RuntimeException | Error e) {
                    release.run();
                    throw e;
                }
                return next.whenComplete((element, error) -> {
                    // no optional is the end too
                    if (error != null || Objects.requireNonNullElse(element, Optional.empty()).isEmpty()) {
                        release.run();
                    }
                });
            }, () -> {
                CompletionStage<Void> closed;
                try {
                    closed = replacement.closeAsync();
                } catch (RuntimeException | Error e) {
                    release.run();
                    throw e;
                }
                return closed.whenComplete((ignored, error) -> release.run());
            });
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
            return decoding.read(BodyElements::next, e -> {
                checkClosed(e);
                return CompletableFuture.failedStage(e);
            });
        }

        @Override
        public CompletionStage<Void> forEach(Function<? super E, ? extends CompletionStage<?>> consumer) {
            Objects.requireNonNull(consumer, "consumer");
            return decoding.read(elements -> elements.forEach(consumer), e -> {
                checkClosed(e);
                close();
                return CompletableFuture.failedStage(e);
            });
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
            return decoding.ifDecoded(BodyElements::poll, () -> {
                checkClosed(null);
                return null;
            });
        }

        @Override
        public State state() {
            return decoding.ifDecoded(BodyElements::state, () -> decoding.failure() == null ? State.PENDING : State.FAILED);
        }

        @Override
        public @Nullable Throwable failure() {
            return decoding.ifDecoded(BodyElements::failure, decoding::failure);
        }

        @Override
        public CompletionStage<Void> closeAsync() {
            return decoding.ifDecoded(BodyElements::closeAsync, BodyElements.super::closeAsync);
        }

        @Override
        public void close() {
            decoding.close();
        }
    }
}
