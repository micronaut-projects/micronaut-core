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
package io.micronaut.http.server.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.context.event.HttpRequestTerminatedEvent;
import io.micronaut.http.netty.channel.EventLoopGroupRegistry;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.EventLoopGroup;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TerminatedEventLoopResponseCleanupTest {
    private static final String SPEC_NAME = "TerminatedEventLoopResponseCleanupTest";

    @Test
    void responseCompletedAfterWorkerLoopTerminatedIsReleased() throws Exception {
        LateController.RESPONSES.clear();
        TerminatedRequests.COUNT.set(0);
        Map<String, Object> properties = Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.port", -1,
            "micronaut.netty.event-loops.terminated-worker.num-threads", 1,
            "micronaut.server.netty.worker.event-loop-group", "terminated-worker"
        );

        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.getOutputStream().write("GET /late HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.UTF_8));

            CompletableFuture<ByteBuf> response = LateController.RESPONSES.poll(10, TimeUnit.SECONDS);
            assertNotNull(response);

            EventLoopGroup worker = server.getApplicationContext().getBean(EventLoopGroupRegistry.class)
                .getEventLoopGroup("terminated-worker").orElseThrow();
            worker.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();

            ByteBuf body = Unpooled.copiedBuffer("late", StandardCharsets.UTF_8);
            response.complete(body);

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((body.refCnt() != 0 || TerminatedRequests.COUNT.get() != 1) && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }

            assertAll(
                () -> assertEquals(0, body.refCnt(), "reference count of the response body"),
                () -> assertEquals(1, TerminatedRequests.COUNT.get(), "HttpRequestTerminatedEvent count")
            );
        }
    }

    @Controller("/late")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class LateController {
        private static final BlockingQueue<CompletableFuture<ByteBuf>> RESPONSES = new LinkedBlockingQueue<>();

        @Get
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        CompletableFuture<ByteBuf> late(HttpRequest<?> request) {
            ((NettyHttpRequest<?>) request).addDisposalResource(() -> {
                throw new IllegalStateException("cleanup failed");
            });
            CompletableFuture<ByteBuf> response = new CompletableFuture<>();
            RESPONSES.add(response);
            return response;
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class TerminatedRequests implements ApplicationEventListener<HttpRequestTerminatedEvent> {
        private static final AtomicInteger COUNT = new AtomicInteger();

        @Override
        public void onApplicationEvent(HttpRequestTerminatedEvent event) {
            COUNT.incrementAndGet();
        }
    }
}
