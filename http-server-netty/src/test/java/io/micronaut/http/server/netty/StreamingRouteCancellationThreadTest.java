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
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.http.sse.Event;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * When the client disconnects, the publisher of a route with an executor is cancelled on that executor, not on the
 * event loop, which the route may block.
 */
class StreamingRouteCancellationThreadTest {
    private static final String SPEC_NAME = "StreamingRouteCancellationThreadTest";
    private static final String SINGLE = "single-thread";
    private static final int TIMEOUT_SECONDS = 10;

    private ApplicationContext ctx;
    private EmbeddedServer server;
    private Routes routes;

    @BeforeEach
    void start() {
        ctx = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.port", -1,
            "micronaut.netty.event-loops.default.num-threads", 1,
            "micronaut.executors." + SINGLE + ".type", "fixed",
            "micronaut.executors." + SINGLE + ".n-threads", 1
        ));
        server = ctx.getBean(EmbeddedServer.class).start();
        routes = ctx.getBean(Routes.class);
    }

    @AfterEach
    void stop() {
        routes.release.countDown();
        ctx.close();
    }

    @ParameterizedTest
    @CsvSource({
        "flux, io-executor",
        "response, io-executor",
        "blocking, virtual-executor"
    })
    void aDisconnectCancelsOnTheExecutorOfTheRoute(String path, String threadPrefix) throws Exception {
        disconnectAfterFirstEvent(path);

        Finished finished = routes.finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(SignalType.CANCEL, finished.signal());
        assertTrue(finished.thread().startsWith(threadPrefix), finished.thread());
        assertTrue(finished.hasRequest(), "The request context should be propagated to the cancellation");
    }

    @Test
    void aCancellationThatBlocksDoesNotHoldUpOtherRequests() throws Exception {
        disconnectAfterFirstEvent("blocks-in-finally");
        routes.finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

        // the only event loop thread has to answer while the cancellation still blocks
        try (Socket socket = open("ping")) {
            readUntil(socket, "pong");
        }
        assertEquals(1, routes.release.getCount());
    }

    @Test
    void aStreamIsCancelledWhenTheThreadsOfItsExecutorAreHeldUntilThen() throws Exception {
        try (Socket socket = open("single")) {
            readUntil(socket, "data: first");
            // like a publisher that loops on the thread until it is cancelled
            CountDownLatch held = new CountDownLatch(1);
            ctx.getBean(ExecutorService.class, Qualifiers.byName(SINGLE)).execute(() -> {
                held.countDown();
                routes.awaitRelease();
            });
            assertTrue(held.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }

        assertNotOnEventLoop(routes.finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertEquals(1, routes.release.getCount());
    }

    @Test
    void aStreamIsCancelledWhenItsExecutorRejectsTheCancellation() throws Exception {
        try (Socket socket = open("single")) {
            readUntil(socket, "data: first");
            ctx.getBean(ExecutorService.class, Qualifiers.byName(SINGLE)).shutdown();
        }

        assertNotOnEventLoop(routes.finished.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static void assertNotOnEventLoop(Finished finished) {
        assertEquals(SignalType.CANCEL, finished.signal());
        assertFalse(finished.thread().contains("eventLoop"), finished.thread());
    }

    private void disconnectAfterFirstEvent(String path) throws IOException {
        try (Socket socket = open(path)) {
            readUntil(socket, "data: first");
        }
    }

    private Socket open(String path) throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
        socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        String request = "GET /cancellation-thread/" + path + " HTTP/1.1\r\nHost: localhost\r\n\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        return socket;
    }

    private static void readUntil(Socket socket, String marker) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder received = new StringBuilder();
        while (received.indexOf(marker) == -1) {
            int b = in.read();
            assertTrue(b != -1, () -> "The connection ended before '" + marker + "', got: " + received);
            received.append((char) b);
        }
    }

    record Finished(SignalType signal, String thread, boolean hasRequest) {
    }

    @Controller("/cancellation-thread")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Routes {
        final CompletableFuture<Finished> finished = new CompletableFuture<>();
        final CountDownLatch release = new CountDownLatch(1);

        @ExecuteOn(TaskExecutors.IO)
        @Get(uri = "/flux", produces = MediaType.TEXT_EVENT_STREAM)
        Flux<Event<String>> flux() {
            return firstEventOnly();
        }

        @ExecuteOn(TaskExecutors.IO)
        @Get(uri = "/response", produces = MediaType.TEXT_EVENT_STREAM)
        Mono<HttpResponse<Publisher<Event<String>>>> response() {
            return Mono.just(HttpResponse.ok(firstEventOnly()));
        }

        @ExecuteOn(TaskExecutors.BLOCKING)
        @Get(uri = "/blocking", produces = MediaType.TEXT_EVENT_STREAM)
        Flux<Event<String>> blocking() {
            return firstEventOnly();
        }

        @ExecuteOn(SINGLE)
        @Get(uri = "/single", produces = MediaType.TEXT_EVENT_STREAM)
        Flux<Event<String>> single() {
            return firstEventOnly();
        }

        @ExecuteOn(TaskExecutors.IO)
        @Get(uri = "/blocks-in-finally", produces = MediaType.TEXT_EVENT_STREAM)
        Flux<Event<String>> blocksInFinally() {
            return firstEventOnly().doFinally(signal -> awaitRelease());
        }

        @Get("/ping")
        String ping() {
            return "pong";
        }

        void awaitRelease() {
            try {
                // longer than the test waits for anything, so that it can't pass because this gave up
                release.await(3 * TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private Flux<Event<String>> firstEventOnly() {
            return Flux.just(Event.of("first")).concatWith(Flux.never()).doFinally(this::finish);
        }

        private void finish(SignalType signal) {
            finished.complete(new Finished(signal, Thread.currentThread().getName(), ServerRequestContext.currentRequest().isPresent()));
        }
    }
}
