package io.micronaut.http.server.netty.limit;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.server.annotation.PreMatching;
import io.micronaut.http.server.limit.ConcurrencyLimit;
import io.micronaut.http.server.limit.ConcurrencyLimitExceededException;
import io.micronaut.http.server.limit.ConcurrencyLimitFilter;
import io.micronaut.http.server.limit.ConcurrencyLimitKeyResolver;
import io.micronaut.http.server.limit.ConcurrencyLimiter;
import io.micronaut.http.server.limit.ConcurrencyLimiterRegistry;
import io.micronaut.http.server.limit.ConcurrencyLimiterSnapshot;
import io.micronaut.http.server.limit.GlobalConcurrencyLimitFilter;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.web.router.builder.HttpRouteBuilder;
import io.micronaut.web.router.builder.HttpRoutes;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.ServerWebSocket;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Sinks;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyLimitTest {
    private static final String SPEC_NAME = "ConcurrencyLimitTest";
    private static final long TIMEOUT_SECONDS = 10;

    private static ApplicationContext ctx;
    private static EmbeddedServer server;
    private static HttpClient client;
    private static Gates gates;
    private static ConcurrencyLimiterRegistry registry;

    @BeforeAll
    static void start() {
        ctx = ApplicationContext.run(Map.ofEntries(
            Map.entry("spec.name", SPEC_NAME),
            Map.entry("micronaut.server.port", -1),
            Map.entry("micronaut.server.concurrency-limits.default.max-concurrent", 2),
            Map.entry("micronaut.server.concurrency-limits.blocking.max-concurrent", 2),
            Map.entry("micronaut.server.concurrency-limits.routes.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.waiting.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.waiting.max-wait-time", "10s"),
            Map.entry("micronaut.server.concurrency-limits.short-wait.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.short-wait.max-wait-time", "200ms"),
            Map.entry("micronaut.server.concurrency-limits.keyed.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.custom.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.custom.retry-after", "0s"),
            Map.entry("micronaut.server.concurrency-limits.timed-out.max-concurrent", 2),
            Map.entry("micronaut.server.concurrency-limits.secured.max-concurrent", 1),
            Map.entry("micronaut.server.concurrency-limits.secured.position", "after-security")
        ));
        server = ctx.getBean(EmbeddedServer.class).start();
        gates = ctx.getBean(Gates.class);
        registry = ctx.getBean(ConcurrencyLimiterRegistry.class);
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    }

    @AfterEach
    void releaseGates() {
        // a test that failed before it released its requests must not hold their permits for the next
        gates.releaseAll();
    }

    @AfterAll
    static void stop() {
        // close() would wait for exchanges that a failed test left pending
        client.shutdownNow();
        ctx.close();
    }

    @Test
    void capsConcurrentRequestsAndRejectsWith503() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("blocking");
        long rejectedBefore = limiter.snapshot().rejected();
        String a = id();
        String b = id();
        var first = get("/limited/" + a);
        var second = get("/limited/" + b);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        gates.entered(b).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(2, limiter.snapshot().inUse());

        String c = id();
        var rejected = get("/limited/" + c).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(503, rejected.statusCode());
        assertEquals("1", rejected.headers().firstValue("Retry-After").orElseThrow());
        assertFalse(gates.entered(c).isDone(), "a rejected request must not reach the route");
        assertEquals(rejectedBefore + 1, limiter.snapshot().rejected());

        // routes without a limit are not affected while the limit is full
        assertEquals(200, get("/open").get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        // a request that matches no route is answered with 404, not with a configuration error
        assertEquals(404, get("/limited-missing/x/y").get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());

        gates.release(a);
        gates.release(b);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(200, second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void releasesThePermitWhenTheRouteFails() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("blocking");
        for (int i = 0; i < 5; i++) {
            String a = id();
            var response = get("/limited/" + a);
            gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            gates.fail(a);
            assertEquals(500, response.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        }
        awaitIdle(limiter);
    }

    @Test
    void classAnnotationWithoutNameUsesTheDefaultLimit() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter(ConcurrencyLimit.DEFAULT);
        String a = id();
        var response = get("/default/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(1, limiter.snapshot().inUse());
        gates.release(a);
        assertEquals(200, response.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void holdsThePermitUntilTheStreamedResponseIsWritten() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("blocking");
        String a = id();
        var response = client.sendAsync(request("/limited/stream/" + a), java.net.http.HttpResponse.BodyHandlers.ofInputStream());
        Sinks.Many<String> sink = gates.stream(a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        sink.tryEmitNext("first");
        InputStream body = response.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).body();
        byte[] first = body.readNBytes(5);
        assertEquals("first", new String(first, StandardCharsets.UTF_8));
        // the route returned and the headers are written, but the body is not done yet
        Thread.sleep(100);
        assertEquals(1, limiter.snapshot().inUse());

        sink.tryEmitNext("last");
        sink.tryEmitComplete();
        assertEquals("last", new String(body.readAllBytes(), StandardCharsets.UTF_8));
        awaitIdle(limiter);
    }

    @Test
    void holdsThePermitWhileTheRouteRunsAfterTheClientWentAway() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("blocking");
        String a = id();
        try (Socket socket = new Socket("localhost", server.getPort())) {
            OutputStream out = socket.getOutputStream();
            out.write(("GET /limited/" + a + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        // the client is gone, but the route still runs and counts against the limit
        Thread.sleep(200);
        assertEquals(1, limiter.snapshot().inUse());
        gates.release(a);
        awaitIdle(limiter);
    }

    @Test
    void doesNotLeakPermitsOfAbandonedRequests() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("blocking");
        for (int i = 0; i < 100; i++) {
            String a = id();
            try (Socket socket = new Socket("localhost", server.getPort())) {
                OutputStream out = socket.getOutputStream();
                out.write(("GET /limited/" + a + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
            gates.release(a);
            // the permit is released once the server noticed that the client went away, which
            // can be after the route returned: a leaked permit never is
            awaitIdle(limiter);
        }
        awaitIdle(limiter);
    }

    @Test
    void limitsRoutesOfTheRouteBuilder() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("routes");
        String a = id();
        var first = get("/routes/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(503, get("/routes/" + id()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        gates.release(a);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void waitingRequestIsHandedThePermit() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("waiting");
        String a = id();
        String b = id();
        var first = get("/limited/waiting/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var second = get("/limited/waiting/" + b);
        await(() -> limiter.snapshot().waiting() == 1);
        assertFalse(gates.entered(b).isDone());

        gates.release(a);
        gates.entered(b).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // the permit moved from the first request to the second
        assertEquals(1, limiter.snapshot().inUse());
        assertEquals(0, limiter.snapshot().waiting());
        gates.release(b);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(200, second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void waitingRequestLeavesTheQueueWhenItsClientGoesAway() throws Exception {
        assertWaitingRequestLeavesTheQueueWhenItsClientGoesAway("");
    }

    @Test
    void wrappedWaitingRequestLeavesTheQueueWhenItsClientGoesAway() throws Exception {
        // a filter before the limit continues with a plain wrapper of the request
        assertWaitingRequestLeavesTheQueueWhenItsClientGoesAway("?wrap=true");
    }

    private static void assertWaitingRequestLeavesTheQueueWhenItsClientGoesAway(String query) throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("waiting");
        long rejectedBefore = limiter.snapshot().rejected();
        String a = id();
        String b = id();
        var first = get("/limited/waiting/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try (Socket socket = new Socket("localhost", server.getPort())) {
            OutputStream out = socket.getOutputStream();
            out.write(("GET /limited/waiting/" + b + query + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.flush();
            await(() -> limiter.snapshot().waiting() == 1);
        }
        // it leaves the queue when its client goes away, well before its wait of 10s times out
        await(() -> limiter.snapshot().waiting() == 0, Duration.ofSeconds(3));
        assertEquals(0, limiter.snapshot().rejected() - rejectedBefore, "the waiting request timed out instead");
        gates.release(a);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
        // the permit was not handed to the abandoned request, so its route never ran
        assertFalse(gates.entered(b).isDone());
    }

    @Test
    void waitingRequestIsRejectedAfterTheMaximumWaitTime() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("short-wait");
        String a = id();
        var first = get("/limited/short-wait/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        long start = System.nanoTime();
        assertEquals(503, get("/limited/short-wait/" + id()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(150));
        assertEquals(0, limiter.snapshot().waiting());
        assertEquals(1, limiter.snapshot().inUse());
        gates.release(a);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void requestKeysHaveIndependentLimits() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("keyed");
        String a = id();
        String b = id();
        var first = get("/limited/keyed/" + a, "tenant-1");
        var second = get("/limited/keyed/" + b, "tenant-2");
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        gates.entered(b).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(2, limiter.snapshot().inUse());
        assertEquals(503, get("/limited/keyed/" + id(), "tenant-1").get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        gates.release(a);
        gates.release(b);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(200, second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void rejectionCanBeAnsweredByAnErrorRoute() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("custom");
        String a = id();
        var first = get("/custom/" + a);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var rejected = get("/custom/" + id()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(429, rejected.statusCode());
        assertEquals("busy: custom", rejected.body());
        gates.release(a);
        assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void globalLimitAppliesToEveryRequest() throws Exception {
        try (ApplicationContext globalCtx = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.port", -1,
            "micronaut.server.concurrency-limits.global.max-concurrent", 1,
            "micronaut.server.concurrency-limits.blocking.max-concurrent", 5
        ))) {
            EmbeddedServer globalServer = globalCtx.getBean(EmbeddedServer.class).start();
            Gates globalGates = globalCtx.getBean(Gates.class);
            ConcurrencyLimiter global = globalCtx.getBean(ConcurrencyLimiterRegistry.class).getLimiter(ConcurrencyLimit.GLOBAL);
            String a = id();
            var first = client.sendAsync(HttpRequestBuilder.get(globalServer, "/limited/" + a), java.net.http.HttpResponse.BodyHandlers.ofString());
            globalGates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            var open = client.send(HttpRequestBuilder.get(globalServer, "/open"), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(503, open.statusCode());
            var missing = client.send(HttpRequestBuilder.get(globalServer, "/missing"), java.net.http.HttpResponse.BodyHandlers.ofString());
            assertEquals(503, missing.statusCode());
            globalGates.release(a);
            assertEquals(200, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
            awaitIdle(global);
            assertEquals(200, client.send(HttpRequestBuilder.get(globalServer, "/open"), java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    @Test
    void webSocketSessionHoldsNoPermit() throws Exception {
        try (ApplicationContext globalCtx = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.port", -1,
            "micronaut.server.concurrency-limits.global.max-concurrent", 1
        ))) {
            EmbeddedServer globalServer = globalCtx.getBean(EmbeddedServer.class).start();
            ConcurrencyLimiter global = globalCtx.getBean(ConcurrencyLimiterRegistry.class).getLimiter(ConcurrencyLimit.GLOBAL);
            WebSocket webSocket = client.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + globalServer.getPort() + "/limited-ws"), new WebSocket.Listener() { })
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            try {
                // the session is open, but released its permit after the handshake
                awaitIdle(global);
                assertEquals(200, client.send(HttpRequestBuilder.get(globalServer, "/open"), java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode());
            } finally {
                webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void rejectedUpgradeHoldsThePermitUntilItsStreamedResponseIsWritten() throws Exception {
        assertRejectedUpgradeHoldsThePermit("/limited-ws");
    }

    @Test
    void rejectedUpgradeWithARewrittenUriHoldsThePermitUntilItsStreamedResponseIsWritten() throws Exception {
        // a pre-matching filter before the limit changes the URI, so the limit sees a wrapper of the request
        assertRejectedUpgradeHoldsThePermit("/limited-ws-rewritten");
    }

    private static void assertRejectedUpgradeHoldsThePermit(String path) throws Exception {
        try (ApplicationContext globalCtx = ApplicationContext.run(Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.port", -1,
            "micronaut.server.concurrency-limits.global.max-concurrent", 1
        ))) {
            EmbeddedServer globalServer = globalCtx.getBean(EmbeddedServer.class).start();
            Gates globalGates = globalCtx.getBean(Gates.class);
            ConcurrencyLimiter global = globalCtx.getBean(ConcurrencyLimiterRegistry.class).getLimiter(ConcurrencyLimit.GLOBAL);
            String a = id();
            Sinks.Many<String> sink = globalGates.stream(a);
            try (Socket socket = new Socket("localhost", globalServer.getPort())) {
                socket.setSoTimeout((int) TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
                OutputStream out = socket.getOutputStream();
                out.write(("GET " + path + "?reject=" + a + " HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                    + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                // the head of a streamed response is written with its first piece
                sink.tryEmitNext("first");
                InputStream in = socket.getInputStream();
                String head = readUntil(in, "\r\n\r\n");
                assertTrue(head.startsWith("HTTP/1.1 200"), head);
                // the filter answered, but its streamed response is not written completely yet
                Thread.sleep(100);
                assertEquals(1, global.snapshot().inUse());
                sink.tryEmitNext("last");
                sink.tryEmitComplete();
                awaitIdle(global);
            }
        }
    }

    @Test
    void negativeRetryAfterIsRefused() {
        try (ApplicationContext invalidCtx = ApplicationContext.run(Map.of(
            "spec.name", "ConcurrencyLimitTest-invalid",
            "micronaut.server.concurrency-limits.invalid.max-concurrent", 1,
            "micronaut.server.concurrency-limits.invalid.retry-after", "-1s"
        ))) {
            Throwable failure = assertThrows(Exception.class, () -> invalidCtx.getBean(ConcurrencyLimiterRegistry.class));
            while (failure.getCause() != null && !(failure instanceof ConfigurationException)) {
                failure = failure.getCause();
            }
            assertInstanceOf(ConfigurationException.class, failure);
            assertTrue(failure.getMessage().contains("retry-after"), failure.getMessage());
        }
    }

    private static String readUntil(InputStream in, String end) throws java.io.IOException {
        StringBuilder read = new StringBuilder();
        while (read.indexOf(end) < 0) {
            int b = in.read();
            if (b < 0) {
                break;
            }
            read.append((char) b);
        }
        return read.toString();
    }

    @Test
    void aFilterBeforeTheLimitThatTimesOutDoesNotLiftTheLimitOfABlockingRoute() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("timed-out");
        BlockingController.PEAK.set(0);
        String a = id();
        String b = id();
        var first = get("/timed-out/" + a);
        var second = get("/timed-out/" + b);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        gates.entered(b).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // the filter before the limit answers both while their routes still block their threads
        assertEquals(500, first.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(500, second.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(2, limiter.snapshot().inUse(), "the abandoned routes still hold their permits");

        String c = id();
        assertEquals(503, get("/timed-out/" + c).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertFalse(gates.entered(c).isDone(), "a rejected request must not reach the route");
        assertEquals(2, BlockingController.PEAK.get());

        // the permits come back once the routes return
        gates.release(a);
        gates.release(b);
        awaitIdle(limiter);
        String d = id();
        gates.release(d);
        assertEquals(200, get("/timed-out/" + d).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
        assertEquals(2, BlockingController.PEAK.get());
    }

    @Test
    void aLimitAfterSecurityTakesNoPermitForUnauthenticatedRequestsAndIsKeyedByTheUser() throws Exception {
        ConcurrencyLimiter limiter = registry.getLimiter("secured");
        long rejectedBefore = limiter.snapshot().rejected();
        String a = id();
        var alice = get("/secured/" + a, "alice", null);
        gates.entered(a).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(1, limiter.snapshot().inUse());

        // the security filter answers an unauthenticated request before the limit sees it
        assertEquals(401, get("/secured/" + id(), null, null).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(rejectedBefore, limiter.snapshot().rejected());
        assertEquals(1, limiter.snapshot().inUse());

        // the key resolver sees the authenticated user: another user has a limit of its own
        String b = id();
        var bob = get("/secured/" + b, "bob", null);
        gates.entered(b).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(2, limiter.snapshot().inUse());
        assertEquals(503, get("/secured/" + id(), "alice", null).get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());

        gates.release(a);
        gates.release(b);
        assertEquals(200, alice.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        assertEquals(200, bob.get(TIMEOUT_SECONDS, TimeUnit.SECONDS).statusCode());
        awaitIdle(limiter);
    }

    @Test
    void theGlobalLimitCannotRunAfterSecurity() {
        assertThrows(Exception.class, () -> {
            try (ApplicationContext context = ApplicationContext.run(Map.of(
                "spec.name", SPEC_NAME + "-global-position",
                "micronaut.server.concurrency-limits.global.max-concurrent", 1,
                "micronaut.server.concurrency-limits.global.position", "after-security"))) {
                context.getBean(ConcurrencyLimiterRegistry.class);
            }
        });
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static java.net.http.HttpRequest request(String path) {
        return HttpRequestBuilder.get(server, path);
    }

    private static CompletableFuture<java.net.http.HttpResponse<String>> get(String path) {
        return client.sendAsync(request(path), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static CompletableFuture<java.net.http.HttpResponse<String>> get(String path, @Nullable String user, @Nullable String tenant) {
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path));
        if (user != null) {
            request.header("X-User", user);
        }
        if (tenant != null) {
            request.header("X-Tenant", tenant);
        }
        return client.sendAsync(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static CompletableFuture<java.net.http.HttpResponse<String>> get(String path, String tenant) {
        var request = java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path))
            .header("X-Tenant", tenant)
            .build();
        return client.sendAsync(request, java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private static void awaitIdle(ConcurrencyLimiter limiter) throws Exception {
        try {
            await(() -> isIdle(limiter.snapshot()));
        } catch (AssertionError e) {
            throw new AssertionError("limiter not idle: " + limiter, e);
        }
    }

    private static boolean isIdle(ConcurrencyLimiterSnapshot snapshot) {
        return snapshot.inUse() == 0 && snapshot.waiting() == 0;
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        await(condition, Duration.ofSeconds(TIMEOUT_SECONDS));
    }

    private static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time");
            }
            Thread.sleep(10);
        }
    }

    private static final class HttpRequestBuilder {
        static java.net.http.HttpRequest get(EmbeddedServer server, String path) {
            return java.net.http.HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path)).build();
        }
    }

    /**
     * The requests in a route: the test sees when a request entered its route and decides when it
     * answers.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    static final class Gates {
        private final Map<String, CompletableFuture<Void>> entered = new ConcurrentHashMap<>();
        private final Map<String, CompletableFuture<String>> responses = new ConcurrentHashMap<>();
        private final Map<String, Sinks.Many<String>> streams = new ConcurrentHashMap<>();

        CompletableFuture<Void> entered(String id) {
            return entered.computeIfAbsent(id, k -> new CompletableFuture<>());
        }

        CompletableFuture<String> enter(String id) {
            CompletableFuture<String> response = responses.computeIfAbsent(id, k -> new CompletableFuture<>());
            entered(id).complete(null);
            return response;
        }

        Sinks.Many<String> stream(String id) {
            return streams.computeIfAbsent(id, k -> Sinks.many().unicast().onBackpressureBuffer());
        }

        void release(String id) {
            responses.computeIfAbsent(id, k -> new CompletableFuture<>()).complete("done");
        }

        void releaseAll() {
            entered.keySet().forEach(this::release);
            streams.values().forEach(Sinks.Many::tryEmitComplete);
        }

        void fail(String id) {
            responses.computeIfAbsent(id, k -> new CompletableFuture<>()).completeExceptionally(new IllegalStateException("failed"));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/limited")
    @ConcurrencyLimit("blocking")
    static final class LimitedController {
        private final Gates gates;

        LimitedController(Gates gates) {
            this.gates = gates;
        }

        @Get("/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        CompletableFuture<String> get(String id) {
            return gates.enter(id);
        }

        @Get("/stream/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        Publisher<String> stream(String id) {
            Sinks.Many<String> sink = gates.stream(id);
            gates.enter(id);
            return sink.asFlux();
        }

        @Get("/waiting/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        @ConcurrencyLimit("waiting")
        CompletableFuture<String> waiting(String id) {
            return gates.enter(id);
        }

        @Get("/short-wait/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        @ConcurrencyLimit("short-wait")
        CompletableFuture<String> shortWait(String id) {
            return gates.enter(id);
        }

        @Get("/keyed/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        @ConcurrencyLimit("keyed")
        CompletableFuture<String> keyed(String id) {
            return gates.enter(id);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/default")
    @ConcurrencyLimit
    static final class DefaultLimitController {
        private final Gates gates;

        DefaultLimitController(Gates gates) {
            this.gates = gates;
        }

        @Get("/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        CompletableFuture<String> get(String id) {
            return gates.enter(id);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/custom")
    @ConcurrencyLimit("custom")
    static final class CustomRejectionController {
        private final Gates gates;

        CustomRejectionController(Gates gates) {
            this.gates = gates;
        }

        @Get("/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        CompletableFuture<String> get(String id) {
            return gates.enter(id);
        }

        @Error(ConcurrencyLimitExceededException.class)
        @Produces(MediaType.TEXT_PLAIN)
        HttpResponse<String> busy(ConcurrencyLimitExceededException e) {
            return HttpResponse.<String>status(HttpStatus.TOO_MANY_REQUESTS).body("busy: " + e.getLimiter().getName());
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerWebSocket("/limited-ws")
    static final class EchoWebSocket {
        @OnMessage
        String echo(String message) {
            return message;
        }
    }

    /**
     * Continues with a plain wrapper of the request before the limit sees it.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/limited/waiting/**")
    static final class WrapRequestFilter implements Ordered {
        @RequestFilter
        CompletableFuture<HttpResponse<?>> wrap(HttpRequest<?> request, FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
            if (request.getParameters().contains("wrap")) {
                continuation.request(new HttpRequestWrapper<>(request));
            }
            return continuation.proceed();
        }

        @Override
        public int getOrder() {
            return ConcurrencyLimitFilter.ORDER - 1;
        }
    }

    /**
     * Rewrites the URI of a request before the global limit sees it.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/limited-ws-rewritten")
    static final class RewriteUriFilter implements Ordered {
        @PreMatching
        @RequestFilter
        void rewrite(MutableHttpRequest<?> request) {
            request.uri(URI.create("/limited-ws?" + request.getUri().getRawQuery()));
        }

        @Override
        public int getOrder() {
            return GlobalConcurrencyLimitFilter.ORDER - 1;
        }
    }

    /**
     * Rejects a WebSocket upgrade with a streamed response when asked to.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/limited-ws")
    static final class RejectUpgradeFilter {
        private final Gates gates;

        RejectUpgradeFilter(Gates gates) {
            this.gates = gates;
        }

        @RequestFilter
        @Nullable HttpResponse<?> reject(HttpRequest<?> request) {
            String id = request.getParameters().get("reject");
            if (id == null) {
                return null;
            }
            return HttpResponse.ok(gates.stream(id).asFlux()).contentType(MediaType.TEXT_PLAIN_TYPE);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/open")
    static final class OpenController {
        @Get
        @Produces(MediaType.TEXT_PLAIN)
        String get() {
            return "ok";
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    static final class LimitedRoutes implements HttpRoutes {
        private final Gates gates;

        LimitedRoutes(Gates gates) {
            this.gates = gates;
        }

        @Override
        public void routes(HttpRouteBuilder routes) {
            routes.GET("/routes/{id}")
                .annotate(ConcurrencyLimit.class, limit -> limit.value("routes"))
                .handleAsync((request, pathVariables) -> gates.enter(pathVariables.getString("id"))
                    .thenApply(body -> HttpResponse.ok(body).contentType(MediaType.TEXT_PLAIN_TYPE)));
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    @Named("keyed")
    static final class TenantKeyResolver implements ConcurrencyLimitKeyResolver {
        @Override
        public Object resolveKey(HttpRequest<?> request) {
            return request.getHeaders().get("X-Tenant", String.class).orElse("");
        }
    }
    /**
     * A blocking route, which counts the routes running at the same time.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/timed-out")
    @ConcurrencyLimit("timed-out")
    static final class BlockingController {
        static final AtomicInteger RUNNING = new AtomicInteger();
        static final AtomicInteger PEAK = new AtomicInteger();
        private final Gates gates;

        BlockingController(Gates gates) {
            this.gates = gates;
        }

        @Get("/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        @ExecuteOn(TaskExecutors.BLOCKING)
        String get(String id) {
            PEAK.accumulateAndGet(RUNNING.incrementAndGet(), Math::max);
            try {
                return gates.enter(id).join();
            } finally {
                RUNNING.decrementAndGet();
            }
        }
    }

    /**
     * Times out the requests of the blocking route before the limit.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/timed-out/**")
    static final class TimeoutFilter implements Ordered {
        @RequestFilter
        CompletableFuture<HttpResponse<?>> timeout(FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
            return continuation.proceed().orTimeout(200, TimeUnit.MILLISECONDS);
        }

        @Override
        public int getOrder() {
            return ConcurrencyLimitFilter.ORDER - 1;
        }
    }

    /**
     * Stands in for the security filters: answers a request without a user with 401.
     */
    @Requires(property = "spec.name", value = SPEC_NAME)
    @ServerFilter("/secured/**")
    static final class FakeSecurityFilter implements Ordered {
        @RequestFilter
        @Nullable HttpResponse<?> authenticate(HttpRequest<?> request) {
            String user = request.getHeaders().get("X-User");
            if (user == null) {
                return HttpResponse.unauthorized();
            }
            request.setAttribute("user", user);
            return null;
        }

        @Override
        public int getOrder() {
            return ServerFilterPhase.SECURITY.order();
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Controller("/secured")
    @ConcurrencyLimit("secured")
    static final class SecuredController {
        private final Gates gates;

        SecuredController(Gates gates) {
            this.gates = gates;
        }

        @Get("/{id}")
        @Produces(MediaType.TEXT_PLAIN)
        CompletableFuture<String> get(String id) {
            return gates.enter(id);
        }
    }

    @Requires(property = "spec.name", value = SPEC_NAME)
    @Singleton
    @Named("secured")
    static final class UserKeyResolver implements ConcurrencyLimitKeyResolver {
        @Override
        public Object resolveKey(HttpRequest<?> request) {
            // set by the security filter, which ran before the limit
            return request.getAttribute("user", String.class).orElseThrow();
        }
    }
}
