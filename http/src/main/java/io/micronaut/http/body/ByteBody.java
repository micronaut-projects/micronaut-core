/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.http.body;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.http.body.stream.ByteBodyElements;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.body.stream.BodyPublishers;
import io.micronaut.http.body.stream.NoTrailers;
import org.jetbrains.annotations.Contract;
import org.reactivestreams.Publisher;

import java.io.IOException;
import java.io.InputStream;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * This class represents a stream of bytes from an HTTP connection. These bytes may be streamed or
 * fully in memory, depending on implementation.
 * <p>Each {@link ByteBody} may only be used once for a "primary" operation (such as
 * {@link #toInputStream()}). However, <i>before</i> that primary operation, it may be
 * {@link #split() split} multiple times. Splitting returns a new {@link ByteBody} that is
 * independent. That means if you want to do two primary operations on the same
 * {@link ByteBody}, you can instead split it once and then do one of the primary operations
 * on the body returned by {@link #split()}.
 * <p>To ensure resource cleanup, {@link #split()} returns a {@link CloseableByteBody}. This
 * body must be closed if no terminal operation is performed, otherwise there may be a memory leak
 * or stalled connection!
 * <p>An individual {@link ByteBody} is <i>not</i> thread-safe: You may not call
 * {@link #split()} concurrently from multiple threads for example. However, the new
 * {@link ByteBody} returned from {@link #split()} is independent, so you may use it on a
 * different thread as this one.
 *
 * @author Jonas Konrad
 * @since 4.5.0
 */
@Experimental
public sealed interface ByteBody permits AvailableByteBody, CloseableByteBody, InternalByteBody {
    /**
     * Equivalent to {@code split(SplitBackpressureMode.SLOWEST)}.
     * <p><b>Both bodies must be read at the same time.</b> With {@code SLOWEST}, data is only
     * requested from upstream when <i>both</i> bodies want more. If one body is only read after
     * the other has completed (for example a filter that buffers the split body and then lets the
     * route read the original), the first body never completes: the server stops reading after
     * its initial window (about 64 KiB on Netty), a request with {@code Expect: 100-continue}
     * never gets its {@code 100 Continue}, and the request hangs until the idle timeout. Use
     * {@link #split(SplitBackpressureMode) split(SplitBackpressureMode.FASTEST)} for that
     * pattern. See {@link SplitBackpressureMode} for how to choose a mode.
     *
     * @return The newly split body. Must be closed by the caller, unless a terminal operation is
     * performed on it
     */
    default CloseableByteBody split() {
        return split(SplitBackpressureMode.SLOWEST);
    }

    /**
     * Create a new, independent {@link ByteBody} that contains the same data as this one.
     *
     * @param backpressureMode How to handle backpressure between the old and new body. See
     *                         {@link SplitBackpressureMode} documentation
     * @return The newly split body. Must be closed by the caller, unless a terminal operation is
     * performed on it
     */
    CloseableByteBody split(SplitBackpressureMode backpressureMode);

    /**
     * Signal that the upstream may discard any remaining body data. Only if all consumers of the
     * body allow discarding will the body be discarded, otherwise it will still be sent to all
     * consumers. It is an optional operation.
     * <p>Discarding may be implemented e.g. by closing the input side of an HTTP/2 stream.
     * <p>This method must be called before any primary operation.
     *
     * @return This body
     */
    @Contract("-> this")
    default ByteBody allowDiscard() {
        return this;
    }

    /**
     * Get the expected length of this body, if known (either from {@code Content-Length} or from
     * previous buffering). The actual length will never exceed this value, though it may sometimes
     * be lower if there is a connection error.
     * <p>This value may go from {@link OptionalLong#empty()} to a known value over the lifetime of
     * this body.
     * <p>This is <i>not</i> a primary operation and does not modify this {@link ByteBody}.
     *
     * @return The expected length of this body
     */
    OptionalLong expectedLength();

    /**
     * Get this body as an {@link InputStream}.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * @return The streamed bytes
     */
    InputStream toInputStream();

    /**
     * Get this body as a reactive stream of byte arrays.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * @return The streamed bytes
     */
    Publisher<byte []> toByteArrayPublisher();

    /**
     * Get this body as a reactive stream of {@link ReadBuffer}s. Note that the caller must take
     * care to release the returned buffers.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * @return The streamed bytes
     */
    default Publisher<ReadBuffer> toReadBufferPublisher() {
        return BodyPublishers.map(toByteArrayPublisher(), ReadBufferFactory.getJdkFactory()::adapt);
    }

    /**
     * Get this body as {@link ReadBuffer}s pulled one at a time, without Reactive Streams: a
     * piece of the body is read when {@link BodyElements#next()} asks for it. The caller must
     * close the buffers it receives, and {@link BodyElements#close() close} the elements if it
     * does not read them to the end, which discards the rest of the body.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * <p>Once a requested piece is delivered, one additional piece may be received ahead of
     * the next read. This prefetch never decodes an element ahead of the caller.</p>
     *
     * @return The pieces of the body
     * @since 5.3.0
     */
    @Experimental
    default BodyElements<ReadBuffer> toReadBufferElements() {
        return ByteBodyElements.readBuffers(move());
    }

    /**
     * Get this body as a reactive stream of {@link ByteBuffer}s. Note that the buffers may be
     * {@link io.micronaut.core.io.buffer.ReferenceCounted reference counted}, and the caller must
     * take care of releasing them.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * @return The streamed bytes
     */
    default Publisher<ByteBuffer<?>> toByteBufferPublisher() {
        return BodyPublishers.map(toReadBufferPublisher(), rb -> {
            try (rb) {
                return rb.toByteBuffer();
            }
        }, BodyPublishers::closeReadBuffer);
    }

    /**
     * Buffer the full body and return an {@link CompletableFuture} that will complete when all
     * bytes are available, or an error occurs.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     *
     * @return A future that completes when all bytes are available
     */
    CompletableFuture<? extends CloseableAvailableByteBody> buffer();

    /**
     * Create a new {@link CloseableByteBody} with the same content but an independent lifecycle,
     * claiming this body in the process.
     * <p>This is a primary operation. After this operation, no other primary operation or
     * {@link #split()} may be done.
     * <p>The purpose of this method is to <i>move</i> the data to a different component in an
     * application, making clear that the receiving component claims ownership of the body. If the
     * sending component then closes the original {@link ByteBody} for example, it will have no
     * impact on the new {@link CloseableByteBody} that the receiver is working with.
     *
     * @return A new {@link CloseableByteBody} with the same content.
     * @since 4.8.0
     */
    CloseableByteBody move();

    /**
     * Get the trailers of this body: the header fields that follow the last bytes of a chunked
     * HTTP/1 message or of an HTTP/2 stream, e.g. {@code grpc-status}. The returned stage
     * completes when the body has ended, with empty headers if the message carried no trailers,
     * and fails when the body fails. A body that cannot carry trailers, such as a body created
     * from bytes in memory, returns a stage that is already complete with empty headers.
     * <p>The stage only completes once the body has been read to its end: the trailers follow
     * the last bytes, so the stage of a body that is never read may never complete. Read the body
     * (or {@link #buffer()} it) first, or {@link #split()} it and read the split body.
     * <p>The trailers are shared by the bodies returned from {@link #split()} and
     * {@link #move()}, and they are kept by the body that {@link #buffer()} completes with, and
     * by its splits. A body created in code carries trailers when it is created with
     * {@link ByteBodyFactory#withTrailers(CloseableByteBody, CompletionStage)}.
     * <p>This is <i>not</i> a primary operation and does not modify this {@link ByteBody}.
     *
     * @return The trailers of this body
     * @since 5.3.0
     */
    default CompletionStage<HttpHeaders> trailers() {
        return NoTrailers.STAGE;
    }

    /**
     * Debug trace for leak detection.
     */
    default void touch() {
    }

    /**
     * This enum controls how backpressure should be handled if one of the two bodies
     * ("downstreams") is consuming data slower than the other.
     */
    /**
     * How a {@link #split(SplitBackpressureMode) split} requests data from upstream.
     * <p>To choose a mode, ask whether the two bodies are read <i>at the same time</i>:
     * <ul>
     *     <li>If both are read concurrently (e.g. writing two copies to two files), use
     *     {@link #SLOWEST} so that neither has to buffer.</li>
     *     <li>If one body is read to completion before the other is read at all (e.g. a filter
     *     that buffers the body, then the route reads it), use {@link #FASTEST} (or
     *     {@link #NEW}/{@link #ORIGINAL} for the body that is read first). The waiting body
     *     buffers the data in the meantime. {@link #SLOWEST} would stall this pattern: the body
     *     read first never gets more than the initial window of the server, so it never
     *     completes and the other body is never read.</li>
     *     <li>If one body may not be read at all, close it (or call {@link #allowDiscard()}) so
     *     that it does not hold back the other.</li>
     * </ul>
     */
    enum SplitBackpressureMode {
        /**
         * Request data from upstream at the pace of the slowest downstream. Only use this when
         * both bodies are read at the same time: a body that is read only after the other one
         * completed stalls both.
         */
        SLOWEST,
        /**
         * Request data from upstream at the pace of the fastest downstream. Note that this can
         * cause the slower downstream to buffer or drop messages, if it can't keep up.
         */
        FASTEST,
        /**
         * Request data from upstream at the pace of the original downstream. The pace of the
         * consumption of the new body returned by {@link #split(SplitBackpressureMode)} is ignored.
         * Note that this can cause the new downstream to buffer or drop messages, if it can't keep
         * up.
         */
        ORIGINAL,
        /**
         * Request data from upstream at the pace of the new downstream. The pace of the
         * consumption of the original body is ignored. Note that this can cause the new downstream
         * to buffer or drop messages, if it can't keep up.
         */
        NEW
    }

    /**
     * Exception that is sent to subscribers when the body is discarded as a result of
     * {@link #allowDiscard()} calls.
     */
    final class BodyDiscardedException extends IOException {
        BodyDiscardedException() {
        }

        /**
         * Get an instance of this exception. The instance has no stack trace.
         *
         * @return The instance
         */
        public static BodyDiscardedException create() {
            return new BodyDiscardedException();
        }

        @Override
        public Throwable fillInStackTrace() {
            return this;
        }
    }
}
