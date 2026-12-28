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

import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.http.exceptions.BufferLengthExceededException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SharedBufferReentrantTerminationTest {
    private static final BufferConsumer.Upstream UPSTREAM = bytes -> { };

    private static BaseSharedBuffer buffer(BodySizeLimits limits) {
        return new BaseSharedBuffer(ReadBufferFactory.getJdkFactory(), limits, UPSTREAM) {
            @Override
            protected void submitDeferred(Runnable task) {
                task.run();
            }
        };
    }

    private static ReadBuffer bytes(String s) {
        return ReadBufferFactory.getJdkFactory().copyOf(s, StandardCharsets.UTF_8);
    }

    private static final class Recording implements BufferConsumer {
        final List<String> events = new ArrayList<>();

        @Override
        public void add(ReadBuffer rb) {
            try (rb) {
                events.add("add " + rb.toString(StandardCharsets.UTF_8));
            }
        }

        @Override
        public void complete() {
            events.add("complete");
        }

        @Override
        public void error(Throwable e) {
            events.add("error " + e.getClass().getSimpleName());
        }
    }

    @Test
    void aReaderRefusedAfterTheOverflowGetsNothingMore() {
        BaseSharedBuffer buffer = buffer(new BodySizeLimits(Long.MAX_VALUE, 4));
        buffer.reserve0();
        buffer.reserve0();
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);
        buffer.add(bytes("12345678"));
        assertTrue(buffer.isBufferLimitExceeded());

        Recording late = new Recording();
        buffer.subscribe0(late, UPSTREAM);
        buffer.add(bytes("9"));
        buffer.complete();

        assertEquals(List.of("error BufferLengthExceededException"), late.events);
        assertEquals(List.of("add 12345678", "add 9", "complete"), streaming.events);
    }

    @Test
    void everyFullReaderIsFailedAndTheStreamingReaderServedWhenAnOverflowCallbackThrows() {
        BaseSharedBuffer buffer = buffer(new BodySizeLimits(Long.MAX_VALUE, 4));
        buffer.reserve0();
        buffer.reserve0();
        buffer.reserve0();
        var thrown = new AssertionError("overflow callback");
        DelayedExecutionFlow<ReadBuffer> first = DelayedExecutionFlow.create();
        first.onComplete((data, error) -> {
            throw thrown;
        });
        DelayedExecutionFlow<ReadBuffer> second = DelayedExecutionFlow.create();
        buffer.subscribeFull0(first, UPSTREAM, false);
        buffer.subscribeFull0(second, UPSTREAM, false);
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);

        assertSame(thrown, assertThrows(AssertionError.class, () -> buffer.add(bytes("12345678"))));
        assertInstanceOf(BufferLengthExceededException.class, second.tryCompleteError());
        assertEquals(List.of("add 12345678"), streaming.events);
        buffer.complete();
        assertEquals(List.of("add 12345678", "complete"), streaming.events);
    }

    @Test
    void addAndCompleteCompletesTheTrailersWhenAnOverflowCallbackThrows() {
        BaseSharedBuffer buffer = buffer(new BodySizeLimits(Long.MAX_VALUE, 4));
        buffer.reserve0();
        var thrown = new AssertionError("overflow callback");
        DelayedExecutionFlow<ReadBuffer> full = DelayedExecutionFlow.create();
        full.onComplete((data, error) -> {
            throw thrown;
        });
        buffer.subscribeFull0(full, UPSTREAM, false);

        assertSame(thrown, assertThrows(AssertionError.class, () -> buffer.addAndComplete(bytes("12345678"))));
        assertTrue(buffer.getTrailers().toCompletableFuture().isDone());
    }

    @Test
    void streamingReadersGetNoChunkAfterAnOverflowCallbackFailsTheBody() {
        BaseSharedBuffer buffer = buffer(new BodySizeLimits(Long.MAX_VALUE, 4));
        buffer.reserve0();
        buffer.reserve0();
        var thrown = new AssertionError("overflow callback");
        DelayedExecutionFlow<ReadBuffer> full = DelayedExecutionFlow.create();
        full.onComplete((data, error) -> {
            buffer.error(new IllegalArgumentException("failed by the reader"));
            throw thrown;
        });
        buffer.subscribeFull0(full, UPSTREAM, false);
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);

        assertSame(thrown, assertThrows(AssertionError.class, () -> buffer.add(bytes("12345678"))));
        assertEquals(List.of("error IllegalArgumentException"), streaming.events);
    }

    @Test
    void streamingReadersGetNoChunkAfterAnOverflowCallbackCompletesTheBody() {
        BaseSharedBuffer buffer = buffer(new BodySizeLimits(Long.MAX_VALUE, 4));
        buffer.reserve0();
        buffer.reserve0();
        DelayedExecutionFlow<ReadBuffer> full = DelayedExecutionFlow.create();
        full.onComplete((data, error) -> buffer.complete());
        buffer.subscribeFull0(full, UPSTREAM, false);
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);

        buffer.add(bytes("12345678"));

        assertEquals(List.of("complete"), streaming.events);
    }

    @Test
    void streamingReadersAreCompletedWhenAFullReaderFailsTheBodyFromItsCompletion() {
        BaseSharedBuffer buffer = buffer(BodySizeLimits.UNLIMITED);
        buffer.reserve0();
        buffer.reserve0();
        var thrown = new AssertionError("completion callback");
        DelayedExecutionFlow<ReadBuffer> full = DelayedExecutionFlow.create();
        full.onComplete((data, error) -> {
            if (data != null) {
                data.close();
            }
            buffer.error(new IllegalArgumentException("failed by the reader"));
            throw thrown;
        });
        buffer.subscribeFull0(full, UPSTREAM, false);
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);

        assertSame(thrown, assertThrows(AssertionError.class, () -> buffer.addAndComplete(bytes("last"))));
        assertEquals(List.of("add last", "complete"), streaming.events);
    }

    @Test
    void streamingReadersFailedByATrailersCallbackGetNoFinalDelivery() {
        BaseSharedBuffer buffer = buffer(BodySizeLimits.UNLIMITED);
        buffer.reserve0();
        Recording streaming = new Recording();
        buffer.subscribe0(streaming, UPSTREAM);
        buffer.getTrailers().whenComplete((headers, error) -> buffer.error(new IllegalArgumentException("failed by trailers")));

        buffer.addAndComplete(bytes("last"));

        assertEquals(List.of("error IllegalArgumentException"), streaming.events);
    }
}
