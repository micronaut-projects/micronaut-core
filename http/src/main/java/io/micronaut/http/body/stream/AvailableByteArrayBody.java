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
package io.micronaut.http.body.stream;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ByteBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.util.ArgumentUtils;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.InternalByteBody;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * {@link io.micronaut.http.body.AvailableByteBody} implementation based on a simple byte array.
 *
 * @author Jonas Konrad
 * @since 4.6.0
 */
@Experimental
public final class AvailableByteArrayBody extends InternalByteBody implements CloseableAvailableByteBody {
    private @Nullable ReadBuffer readBuffer;
    /**
     * The trailers of the body this one buffered, see {@link #trailers()}.
     */
    private final CompletionStage<HttpHeaders> trailers;

    private AvailableByteArrayBody(ReadBuffer readBuffer) {
        this(readBuffer, NoTrailers.STAGE);
    }

    private AvailableByteArrayBody(ReadBuffer readBuffer, CompletionStage<HttpHeaders> trailers) {
        this.readBuffer = Objects.requireNonNull(readBuffer, "readBuffer");
        this.trailers = trailers;
    }

    /**
     * Creates a new {@link AvailableByteArrayBody} instance.
     *
     * @param bufferFactory the {@link ByteBufferFactory} to use for creating buffers
     * @param array         the byte array to wrap
     * @return a new {@link AvailableByteArrayBody} instance
     * @deprecated Construct through {@link io.micronaut.http.body.ByteBodyFactory} instead
     */
    @Deprecated
    public static AvailableByteArrayBody create(ByteBufferFactory<?, ?> bufferFactory, byte [] array) {
        ArgumentUtils.requireNonNull("bufferFactory", bufferFactory);
        ArgumentUtils.requireNonNull("array", array);
        return new AvailableByteArrayBody(ReadBufferFactory.getJdkFactory().adapt(array));
    }

    public static AvailableByteArrayBody create(ReadBuffer readBuffer) {
        return new AvailableByteArrayBody(readBuffer);
    }

    /**
     * Keep the trailers of a body across {@link io.micronaut.http.body.ByteBody#buffer()}: the
     * returned body has the bytes of the given buffered body, which it claims, and the given
     * trailers. A body that is not an {@link AvailableByteArrayBody} is returned as is.
     *
     * @param buffered The buffered body
     * @param trailers The trailers of the body that was buffered
     * @return The buffered body with the trailers
     * @since 5.3.3
     */
    @Internal
    public static CloseableAvailableByteBody withTrailers(CloseableAvailableByteBody buffered, CompletionStage<HttpHeaders> trailers) {
        if (trailers == NoTrailers.STAGE || !(buffered instanceof AvailableByteArrayBody body)) {
            return buffered;
        }
        ReadBuffer rb = body.readBuffer;
        if (rb == null) {
            body.failClaim();
        }
        body.readBuffer = null;
        return new AvailableByteArrayBody(rb, trailers);
    }

    @Override
    public CloseableAvailableByteBody split() {
        if (readBuffer == null) {
            failClaim();
        }
        return new AvailableByteArrayBody(readBuffer.duplicate(), trailers);
    }

    @Override
    public long length() {
        if (readBuffer == null) {
            failClaim();
        }
        return readBuffer.readable();
    }

    @Override
    public byte [] toByteArray() {
        try (ReadBuffer rb = toReadBuffer()) {
            return rb.toArray();
        }
    }

    @Override
    public ReadBuffer toReadBuffer() {
        ReadBuffer a = readBuffer;
        if (a == null) {
            failClaim();
        }
        recordPrimaryOp();
        readBuffer = null;
        BaseSharedBuffer.logClaim();
        return a;
    }

    @SuppressWarnings("deprecation")
    @Override
    public Publisher<ReadBuffer> toReadBufferPublisher() {
        // release the buffer if the subscriber cancels before it took it, e.g. when a wrapper
        // (TrailingByteBody) hides this body from ByteBodyFactory.createClaimingBodyAdapter
        return BodyPublishers.just(toReadBuffer(), ReadBuffer::close);
    }

    @Override
    public CloseableAvailableByteBody move() {
        return new AvailableByteArrayBody(toReadBuffer(), trailers);
    }

    /**
     * The trailers of the body this one buffered, if it was created by buffering a body with
     * trailers, else empty trailers.
     *
     * @return The trailers
     */
    @Override
    public CompletionStage<HttpHeaders> trailers() {
        return trailers;
    }

    @Override
    public void close() {
        ReadBuffer rb = readBuffer;
        if (rb != null) {
            recordClosed();
            rb.close();
            readBuffer = null;
        }
    }

    @Override
    public ExecutionFlow<? extends CloseableAvailableByteBody> bufferFlow() {
        return ExecutionFlow.just(move());
    }

    @Internal
    public ReadBuffer peek() {
        ReadBuffer b = readBuffer;
        if (b == null) {
            failClaim();
        }
        return b;
    }
}
