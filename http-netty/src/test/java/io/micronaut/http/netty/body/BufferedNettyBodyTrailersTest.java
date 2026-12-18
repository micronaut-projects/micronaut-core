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
package io.micronaut.http.netty.body;

import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableAvailableByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.body.stream.BufferConsumer;
import io.micronaut.http.netty.NettyHttpHeaders;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The body that a buffered {@link StreamingNettyByteBody} completes with keeps its trailers, and
 * releases its bytes when it is closed.
 */
class BufferedNettyBodyTrailersTest {

    private static String trailer(ByteBody body) {
        CompletableFuture<HttpHeaders> trailers = body.trailers().toCompletableFuture();
        assertTrue(trailers.isDone(), "the trailers of a buffered body are known");
        return trailers.join().get("grpc-status");
    }

    @Test
    void aBufferedStreamingBodyKeepsItsTrailers() throws Exception {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            NettyByteBodyFactory factory = new NettyByteBodyFactory(channel);
            ByteBodyFactory.StreamingBody streaming = factory.createStreamingBody(BodySizeLimits.UNLIMITED, new BufferConsumer.Upstream() {
                @Override
                public void onBytesConsumed(long bytesConsumed) {
                    // the test adds the bytes itself, whatever the demand
                }

                @Override
                public void allowDiscard() {
                    // nothing to discard: the test completes the body
                }
            });
            StreamingNettyByteBody.SharedBuffer sharedBuffer = (StreamingNettyByteBody.SharedBuffer) streaming.sharedBuffer();
            CompletableFuture<? extends CloseableAvailableByteBody> buffered = streaming.rootBody().buffer();

            ByteBuf buf = PooledByteBufAllocator.DEFAULT.directBuffer().writeBytes("body".getBytes(StandardCharsets.UTF_8));
            sharedBuffer.add(factory.readBufferFactory().adapt(buf));
            DefaultHttpHeaders trailers = new DefaultHttpHeaders();
            trailers.add("grpc-status", "0");
            sharedBuffer.completeWithTrailers(trailers);

            CloseableAvailableByteBody body = buffered.get();
            assertEquals("0", trailer(body));
            // the body is sent on with its trailers, see NettyByteBodyFactory#hasTrailers
            assertTrue(NettyByteBodyFactory.hasTrailers(body));
            try (CloseableAvailableByteBody split = body.split()) {
                assertEquals("0", trailer(split));
            }
            try (CloseableByteBody moved = body.move()) {
                assertEquals("0", trailer(moved));
                assertEquals(1, buf.refCnt(), "the moved body holds the bytes");
            }
            body.close();
            assertEquals(0, buf.refCnt(), "the bytes are released");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void cancellingTheBufferOfABodyWithPendingTrailersReleasesItsBytes() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            NettyByteBodyFactory factory = new NettyByteBodyFactory(channel);
            ByteBuf buf = PooledByteBufAllocator.DEFAULT.directBuffer().writeBytes("body".getBytes(StandardCharsets.UTF_8));
            CompletableFuture<HttpHeaders> pending = new CompletableFuture<>();
            CloseableByteBody withTrailers = factory.withTrailers(factory.adapt(buf), pending);

            CompletableFuture<? extends CloseableAvailableByteBody> buffered = withTrailers.buffer();
            assertTrue(buffered.cancel(false));
            assertEquals(1, buf.refCnt(), "the bytes are held until the trailers arrive");
            DefaultHttpHeaders trailers = new DefaultHttpHeaders();
            trailers.add("grpc-status", "0");
            pending.complete(new NettyHttpHeaders(trailers, ConversionService.SHARED));

            assertEquals(0, buf.refCnt(), "nobody takes the buffered body: its bytes are released");
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
