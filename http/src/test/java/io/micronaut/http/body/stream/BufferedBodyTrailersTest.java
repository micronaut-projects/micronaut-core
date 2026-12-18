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
package io.micronaut.http.body.stream;

import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.InternalByteBody;
import io.micronaut.http.simple.SimpleHttpHeaders;
import io.micronaut.http.simple.SimpleHttpRequest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The body that {@link ByteBody#buffer()} completes with keeps the trailers of the body it
 * buffered, see {@link ByteBody#trailers()}.
 */
class BufferedBodyTrailersTest {
    private static final ByteBodyFactory FACTORY = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);

    private static SimpleHttpHeaders trailers() {
        SimpleHttpHeaders trailers = new SimpleHttpHeaders();
        trailers.add("x-trailer", "value");
        return trailers;
    }

    private static ByteBodyFactory.StreamingBody streaming() {
        return FACTORY.createStreamingBody(BodySizeLimits.UNLIMITED, new BufferConsumer.Upstream() {
            @Override
            public void onBytesConsumed(long bytesConsumed) {
                // the test adds the bytes itself, whatever the demand
            }

            @Override
            public void allowDiscard() {
                // nothing to discard: the test completes the body
            }
        });
    }

    private static String trailer(ByteBody body) {
        CompletableFuture<HttpHeaders> trailers = body.trailers().toCompletableFuture();
        assertTrue(trailers.isDone(), "the trailers of a buffered body are known");
        return trailers.join().get("x-trailer");
    }

    @Test
    void aBufferedStreamingBodyKeepsItsTrailers() throws Exception {
        ByteBodyFactory.StreamingBody streaming = streaming();
        CompletableFuture<? extends CloseableAvailableByteBody> buffered = streaming.rootBody().buffer();
        streaming.sharedBuffer().add(FACTORY.readBufferFactory().copyOf("body", StandardCharsets.UTF_8));
        streaming.sharedBuffer().complete(trailers());

        try (CloseableAvailableByteBody body = buffered.get()) {
            assertEquals("value", trailer(body));
            try (CloseableAvailableByteBody split = body.split()) {
                assertEquals("value", trailer(split));
                assertEquals("body", split.toString(StandardCharsets.UTF_8));
            }
            try (CloseableByteBody moved = body.move()) {
                assertEquals("value", trailer(moved));
                // a buffered body buffers to itself, with the trailers
                try (CloseableAvailableByteBody again = moved.buffer().get()) {
                    assertEquals("value", trailer(again));
                    assertEquals("body", again.toString(StandardCharsets.UTF_8));
                }
            }
        }
    }

    @Test
    void aBufferedStreamingBodyWithoutTrailersHasEmptyTrailers() throws Exception {
        ByteBodyFactory.StreamingBody streaming = streaming();
        CompletableFuture<? extends CloseableAvailableByteBody> buffered = streaming.rootBody().buffer();
        streaming.sharedBuffer().add(FACTORY.readBufferFactory().copyOf("body", StandardCharsets.UTF_8));
        streaming.sharedBuffer().complete();

        try (CloseableAvailableByteBody body = buffered.get()) {
            assertTrue(body.trailers().toCompletableFuture().join().isEmpty());
        }
    }

    @Test
    void aBufferedSplitOfAStreamingBodyKeepsTheTrailers() throws Exception {
        ByteBodyFactory.StreamingBody streaming = streaming();
        CloseableByteBody root = streaming.rootBody();
        CompletableFuture<? extends CloseableAvailableByteBody> buffered = root.split(ByteBody.SplitBackpressureMode.FASTEST).buffer();
        root.close();
        streaming.sharedBuffer().add(FACTORY.readBufferFactory().copyOf("body", StandardCharsets.UTF_8));
        streaming.sharedBuffer().complete(trailers());

        try (CloseableAvailableByteBody body = buffered.get()) {
            assertEquals("value", trailer(body));
        }
    }

    @Test
    void aBufferedBodyWithTrailersKeepsThem() throws Exception {
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.copyOf("body", StandardCharsets.UTF_8), CompletableFuture.completedFuture(trailers()));

        try (CloseableAvailableByteBody body = withTrailers.buffer().get()) {
            assertEquals("value", trailer(body));
            assertEquals("body", body.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void aBufferedBodyWithPendingTrailersCompletesWithThem() throws Exception {
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.copyOf("body", StandardCharsets.UTF_8), pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        assertFalse(buffered.isDone(), "the body ends with its trailers");
        pending.complete(trailers());

        try (CloseableAvailableByteBody body = buffered.get()) {
            assertEquals("value", trailer(body));
        }
    }

    @Test
    void aBufferedBodyWhoseTrailersFailFailsAndReleasesItsBytes() {
        CountingReadBuffer buffer = new CountingReadBuffer("body");
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.adapt(buffer), pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        IOException failure = new IOException("stream reset");
        pending.completeExceptionally(failure);

        ExecutionException e = assertThrows(ExecutionException.class, buffered::get);
        assertSame(failure, e.getCause());
        assertEquals(1, buffer.closes.get(), "the buffered bytes are released");
    }

    @Test
    void cancellingTheBufferOfABodyWithPendingTrailersReleasesItsBytes() {
        CountingReadBuffer buffer = new CountingReadBuffer("body");
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.adapt(buffer), pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        assertTrue(buffered.cancel(false));
        assertEquals(0, buffer.closes.get(), "the bytes are held until the trailers arrive");
        pending.complete(trailers());

        assertEquals(1, buffer.closes.get(), "nobody takes the buffered body: its bytes are released");
    }

    @Test
    void cancellingTheBufferFlowOfABodyWithPendingTrailersReleasesItsBytes() {
        CountingReadBuffer buffer = new CountingReadBuffer("body");
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.adapt(buffer), pending);

        InternalByteBody.bufferFlow(withTrailers).cancel();
        pending.complete(trailers());

        assertEquals(1, buffer.closes.get(), "nobody takes the buffered body: its bytes are released");
    }

    @Test
    void aCustomBufferedBodyKeepsTheTrailers() throws Exception {
        CloseableByteBody withTrailers = FACTORY.withTrailers(new CustomBody(FACTORY.copyOf("body", StandardCharsets.UTF_8)), CompletableFuture.completedFuture(trailers()));

        try (CloseableAvailableByteBody body = withTrailers.buffer().get()) {
            assertEquals("value", trailer(body));
            assertEquals("body", body.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void aCustomBufferedBodyKeepsPendingTrailers() throws Exception {
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        CloseableByteBody withTrailers = FACTORY.withTrailers(new CustomBody(FACTORY.copyOf("body", StandardCharsets.UTF_8)), pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        pending.complete(trailers());
        try (CloseableAvailableByteBody body = buffered.get()) {
            assertEquals("value", trailer(body));
            assertEquals("body", body.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    void aCustomBufferedBodyThatFailsToHandOverItsBytesFailsTheBufferAndIsClosed() {
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        FailingBody custom = new FailingBody(FACTORY.copyOf("body", StandardCharsets.UTF_8));
        CloseableByteBody withTrailers = FACTORY.withTrailers(custom, pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        pending.complete(trailers());

        ExecutionException e = assertThrows(ExecutionException.class, () -> buffered.get(10, TimeUnit.SECONDS));
        assertSame(FailingBody.FAILURE, e.getCause());
        assertTrue(custom.closed, "the custom buffered body is closed");
    }

    @Test
    void aCustomBufferedBodyThatFailsToHandOverItsBytesWithKnownTrailersFailsTheBufferAndIsClosed() {
        FailingBody custom = new FailingBody(FACTORY.copyOf("body", StandardCharsets.UTF_8));
        CloseableByteBody withTrailers = FACTORY.withTrailers(custom, CompletableFuture.completedFuture(trailers()));

        ExecutionException e = assertThrows(ExecutionException.class, () -> withTrailers.buffer().get(10, TimeUnit.SECONDS));
        assertSame(FailingBody.FAILURE, e.getCause());
        assertTrue(custom.closed, "the custom buffered body is closed");
    }

    @Test
    void aCustomBufferedBodyWhoseCloseAlsoFailsStillFailsTheBuffer() {
        CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
        FailingBody custom = new FailingBody(FACTORY.copyOf("body", StandardCharsets.UTF_8), true);
        CloseableByteBody withTrailers = FACTORY.withTrailers(custom, pending);

        CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
        pending.complete(trailers());

        ExecutionException e = assertThrows(ExecutionException.class, () -> buffered.get(10, TimeUnit.SECONDS));
        assertSame(FailingBody.FAILURE, e.getCause(), "the conversion failure is the cause");
        assertTrue(Arrays.asList(e.getCause().getSuppressed()).contains(FailingBody.CLOSE_FAILURE), "the close failure is suppressed");
        assertTrue(custom.closed, "the custom buffered body is closed");
    }

    @Test
    void aCustomBufferedBodyWhoseCloseAlsoFailsWithKnownTrailersStillFailsTheBuffer() {
        FailingBody custom = new FailingBody(FACTORY.copyOf("body", StandardCharsets.UTF_8), true);
        CloseableByteBody withTrailers = FACTORY.withTrailers(custom, CompletableFuture.completedFuture(trailers()));

        ExecutionException e = assertThrows(ExecutionException.class, () -> withTrailers.buffer().get(10, TimeUnit.SECONDS));
        assertSame(FailingBody.FAILURE, e.getCause(), "the conversion failure is the cause");
        assertTrue(custom.closed, "the custom buffered body is closed");
    }

    @Test
    void closingABufferedBodyWithTrailersReleasesItsBytes() throws Exception {
        CountingReadBuffer buffer = new CountingReadBuffer("body");
        CloseableByteBody withTrailers = FACTORY.withTrailers(FACTORY.adapt(buffer), CompletableFuture.completedFuture(trailers()));

        CloseableAvailableByteBody body = withTrailers.buffer().get();
        assertEquals("value", trailer(body));
        body.close();
        assertEquals(1, buffer.closes.get());
    }

    @Test
    void theTrailersOfAServerRequestAreThoseOfItsBody() throws Exception {
        ByteBodyFactory.StreamingBody streaming = streaming();
        ServerRequest request = new ServerRequest(new SimpleHttpRequest<>(HttpMethod.POST, "/items", null), streaming.rootBody());

        CompletionStage<HttpHeaders> trailers = request.trailers();
        assertSame(request.byteBody().trailers(), trailers);
        assertFalse(trailers.toCompletableFuture().isDone(), "the body has not ended");

        // the route reads the body, then the trailers
        CompletableFuture<? extends CloseableAvailableByteBody> buffered = request.byteBody().split(ByteBody.SplitBackpressureMode.FASTEST).buffer();
        streaming.sharedBuffer().add(FACTORY.readBufferFactory().copyOf("body", StandardCharsets.UTF_8));
        streaming.sharedBuffer().complete(trailers());
        buffered.get().close();
        streaming.rootBody().close();

        assertEquals("value", request.trailers().toCompletableFuture().get().get("x-trailer"));
    }

    @Test
    void anAvailableBodyHasNoTrailers() {
        try (CloseableAvailableByteBody body = FACTORY.copyOf("body", StandardCharsets.UTF_8)) {
            assertInstanceOf(AvailableByteArrayBody.class, body);
            assertSame(NoTrailers.STAGE, body.trailers());
        }
    }

    /**
     * A buffered body that is not one of the bodies of the framework: it does not carry trailers.
     */
    private static final class CustomBody implements CloseableAvailableByteBody {
        private final CloseableAvailableByteBody delegate;

        CustomBody(CloseableAvailableByteBody delegate) {
            this.delegate = delegate;
        }

        @Override
        public CloseableAvailableByteBody split() {
            return new CustomBody(delegate.split());
        }

        @Override
        public long length() {
            return delegate.length();
        }

        @Override
        public byte[] toByteArray() {
            return delegate.toByteArray();
        }

        @Override
        public CompletableFuture<? extends CloseableAvailableByteBody> buffer() {
            return CompletableFuture.completedFuture(new CustomBody((CloseableAvailableByteBody) delegate.move()));
        }

        @Override
        public CloseableAvailableByteBody move() {
            return new CustomBody((CloseableAvailableByteBody) delegate.move());
        }

        @Override
        public void close() {
            delegate.close();
        }
    }

    /**
     * A custom buffered body that fails to hand over its bytes.
     */
    private static final class FailingBody implements CloseableAvailableByteBody {
        static final IllegalStateException FAILURE = new IllegalStateException("cannot hand over the bytes");
        static final IllegalStateException CLOSE_FAILURE = new IllegalStateException("cannot close");
        private final CloseableAvailableByteBody delegate;
        private final boolean closeFails;
        volatile boolean closed;

        FailingBody(CloseableAvailableByteBody delegate) {
            this(delegate, false);
        }

        FailingBody(CloseableAvailableByteBody delegate, boolean closeFails) {
            this.delegate = delegate;
            this.closeFails = closeFails;
        }

        @Override
        public CloseableAvailableByteBody split() {
            return delegate.split();
        }

        @Override
        public long length() {
            return delegate.length();
        }

        @Override
        public byte[] toByteArray() {
            throw FAILURE;
        }

        @Override
        public ReadBuffer toReadBuffer() {
            throw FAILURE;
        }

        @Override
        public CompletableFuture<? extends CloseableAvailableByteBody> buffer() {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public CloseableAvailableByteBody move() {
            return this;
        }

        @Override
        public void close() {
            closed = true;
            delegate.close();
            if (closeFails) {
                throw CLOSE_FAILURE;
            }
        }
    }

    /**
     * A server request with the given body.
     */
    private static final class ServerRequest extends HttpRequestWrapper<Object> implements ServerHttpRequest<Object> {
        private final ByteBody body;

        @SuppressWarnings("unchecked")
        ServerRequest(HttpRequest<?> delegate, ByteBody body) {
            super((HttpRequest<Object>) delegate);
            this.body = body;
        }

        @Override
        public ByteBody byteBody() {
            return body;
        }
    }
}
