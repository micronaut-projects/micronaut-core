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
import io.micronaut.http.body.BodyElements;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The decoding of a streamed body once the client filters ran, with the headers they left, e.g. a
 * corrected {@code Content-Type}. A filter that reads the elements itself starts the decoding
 * with the received headers.
 *
 * @param <T> The type of the decoded body, e.g. {@link BodyElements}
 * @since 5.4.0
 */
@Internal
final class DeferredDecoding<T> {

    private final ByteBodyHttpResponse<?> received;
    private final Function<ByteBodyHttpResponse<?>, HttpResponse<T>> decoder;
    private final Consumer<HttpResponse<T>> close;
    /**
     * The response with the status and the headers to decode with.
     */
    private HttpResponse<?> response;
    private @Nullable HttpResponse<T> decoded;
    private @Nullable RuntimeException failure;
    private boolean closed;

    /**
     * @param received The received response, whose bytes this takes over
     * @param decoder  Decodes the bytes of a response, which it takes over
     * @param close    Closes a decoded response that nobody takes
     */
    DeferredDecoding(ByteBodyHttpResponse<?> received,
                     Function<ByteBodyHttpResponse<?>, HttpResponse<T>> decoder,
                     Consumer<HttpResponse<T>> close) {
        this.received = received;
        this.response = received;
        this.decoder = decoder;
        this.close = close;
    }

    /**
     * The filters ran: decode the body with the response they left.
     *
     * @param filtered The response after the filters
     */
    synchronized void filtered(HttpResponse<?> filtered) {
        response = filtered;
    }

    /**
     * Decode the body, unless it was decoded already.
     *
     * @return The response with the decoded body
     */
    synchronized HttpResponse<T> decode() {
        if (failure != null) {
            throw failure;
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
        return result;
    }

    /**
     * @return The decoded body
     */
    T body() {
        return Objects.requireNonNull(decode().body(), "The response has no body");
    }

    private synchronized @Nullable T decodedBody() {
        return decoded == null ? null : decoded.body();
    }

    /**
     * Release the bytes, or the decoded body, when nobody takes the response.
     */
    synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (decoded != null) {
            close.accept(decoded);
        } else {
            received.close();
        }
    }

    /**
     * The elements of a body that is not decoded yet.
     *
     * @param decoding The decoding of the elements
     * @param <E>      The type of an element
     * @return The elements
     */
    static <E> BodyElements<E> elements(DeferredDecoding<BodyElements<E>> decoding) {
        return new DeferredElements<>(decoding);
    }

    /**
     * @param decoding The decoding of the elements
     * @param <E>      The type of an element
     */
    private record DeferredElements<E>(DeferredDecoding<BodyElements<E>> decoding) implements BodyElements<E> {
        @Override
        public CompletionStage<Optional<E>> next() {
            return decoding.body().next();
        }

        @Override
        public @Nullable E poll() {
            BodyElements<E> elements = decoding.decodedBody();
            return elements == null ? null : elements.poll();
        }

        @Override
        public State state() {
            BodyElements<E> elements = decoding.decodedBody();
            return elements == null ? State.PENDING : elements.state();
        }

        @Override
        public @Nullable Throwable failure() {
            BodyElements<E> elements = decoding.decodedBody();
            return elements == null ? null : elements.failure();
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
}
