package io.micronaut.http.server.netty.websocket;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.MediaType;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.runtime.graceful.GracefulShutdownManager;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.ServerWebSocket;
import jakarta.annotation.PreDestroy;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * The {@code 101} of a WebSocket upgrade is written after the responses of the requests
 * pipelined before it on the same connection.
 */
class WebSocketUpgradeResponseOrderTest {
    private static final String SPEC_NAME = "WebSocketUpgradeResponseOrderTest";
    private static final String UPGRADE = "GET /order-ws HTTP/1.1\r\n" +
        "Host: localhost\r\n" +
        "Connection: Upgrade\r\n" +
        "Upgrade: websocket\r\n" +
        "Sec-WebSocket-Version: 13\r\n" +
        "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
        "\r\n";
    private static final String MALFORMED_OFFER = UPGRADE.replace("\r\n\r\n",
        "\r\nSec-WebSocket-Extensions: permessage-deflate; client_max_window_bits=x\r\n\r\n");
    private static final String ECHO = "echo:hi";

    @Test
    void upgradeWaitsForEarlierResponse() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/slow HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE);
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, WebSocketUpgradeResponseOrderTest::hasUpgradeHead);

            String text = received.toString(StandardCharsets.ISO_8859_1);
            Assertions.assertTrue(text.startsWith("HTTP/1.1 200 "), text);
            int slow = text.indexOf("SLOW-BODY");
            int switched = text.indexOf("HTTP/1.1 101 ");
            Assertions.assertTrue(slow > 0, text);
            Assertions.assertTrue(switched > slow, text);

            assertEcho(socket, received);
        }
    }

    @Test
    void upgradeWaitsForEarlierStreamedResponse() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/stream HTTP/1.1\r\nHost: localhost\r\n\r\n");
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            // the upgrade arrives while the earlier response is streaming
            readUntil(socket, received, text -> text.contains("chunk0;"));
            send(socket, UPGRADE);
            readUntil(socket, received, WebSocketUpgradeResponseOrderTest::hasUpgradeHead);

            String text = received.toString(StandardCharsets.ISO_8859_1);
            Assertions.assertTrue(text.startsWith("HTTP/1.1 200 "), text);
            int lastChunk = text.indexOf("chunk3;");
            int end = text.indexOf("\r\n0\r\n\r\n", lastChunk);
            int switched = text.indexOf("HTTP/1.1 101 ");
            Assertions.assertTrue(lastChunk > 0, text);
            Assertions.assertTrue(end > lastChunk, text);
            Assertions.assertTrue(switched > end, text);

            assertEcho(socket, received);
        }
    }

    @Test
    void gracefulShutdownClosesUpgradedConnection() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/slow HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE);
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, WebSocketUpgradeResponseOrderTest::hasUpgradeHead);
            assertEcho(socket, received);

            server.getApplicationContext().getBean(GracefulShutdownManager.class)
                .shutdownGracefully().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void compressionIsNegotiatedAfterEarlierResponse() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/slow HTTP/1.1\r\nHost: localhost\r\n\r\n"
                + UPGRADE.replace("\r\n\r\n", "\r\nSec-WebSocket-Extensions: permessage-deflate\r\n\r\n"));
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, WebSocketUpgradeResponseOrderTest::hasUpgradeHead);

            String text = received.toString(StandardCharsets.ISO_8859_1);
            int slow = text.indexOf("SLOW-BODY");
            int switched = text.indexOf("HTTP/1.1 101 ");
            Assertions.assertTrue(slow > 0, text);
            Assertions.assertTrue(switched > slow, text);
            Assertions.assertTrue(text.substring(switched).toLowerCase().contains("sec-websocket-extensions: permessage-deflate"), text);
        }
    }

    @Test
    void rejectedUpgradeWaitsForEarlierResponse() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            // the handshaker rejects an upgrade without a key
            send(socket, "GET /order/slow HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE.replace("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n", ""));
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            // until the connection is closed
            readUntil(socket, received, text -> false);

            String text = received.toString(StandardCharsets.ISO_8859_1);
            Assertions.assertTrue(text.startsWith("HTTP/1.1 200 "), text);
            int slow = text.indexOf("SLOW-BODY");
            int rejected = text.indexOf("HTTP/1.1 400 ");
            Assertions.assertTrue(slow > 0, text);
            Assertions.assertTrue(rejected > slow, text);
            Assertions.assertFalse(text.contains("HTTP/1.1 101 "), text);
            // the connection is closed after the rejection
            Assertions.assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void rejectedUpgradeIsClosedOnIdle() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.idle-timeout", "1s",
            "micronaut.server.netty.child-options.SO_SNDBUF", 4096));
             Socket socket = new Socket()) {
            socket.setReceiveBufferSize(4096);
            socket.setSoTimeout(5000);
            socket.connect(new InetSocketAddress("localhost", server.getPort()));
            // the first response does not fit the socket buffers, so the rejection is stuck behind it
            send(socket, "GET /order/large HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE.replace("Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n", ""));
            // the client does not read for longer than the idle timeout
            TimeUnit.SECONDS.sleep(3);

            ByteArrayOutputStream received = new ByteArrayOutputStream();
            try {
                readUntil(socket, received, text -> false);
            } catch (SocketException ignored) {
                // reset by the server
            }
            String text = received.toString(StandardCharsets.ISO_8859_1);
            Assertions.assertTrue(text.startsWith("HTTP/1.1 200 "), text);
            Assertions.assertFalse(text.contains("HTTP/1.1 400 "), "The connection was still open");
        }
    }

    @Test
    void gracefulShutdownClosesConnectionWithWaitingUpgrade() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/gated HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE);
            Routes routes = server.getApplicationContext().getBean(Routes.class);
            Assertions.assertTrue(routes.gateReached.await(5, TimeUnit.SECONDS));
            // the filter runs on the event loop, which queues the upgrade before it handles the
            // shutdown
            UpgradeFilter filter = server.getApplicationContext().getBean(UpgradeFilter.class);
            Assertions.assertTrue(filter.reached.await(5, TimeUnit.SECONDS));
            CompletionStage<?> shutdown = server.getApplicationContext().getBean(GracefulShutdownManager.class)
                .shutdownGracefully();
            Assertions.assertFalse(shutdown.toCompletableFuture().isDone());
            routes.gate.tryEmitValue("SLOW-BODY");
            shutdown.toCompletableFuture().get(5, TimeUnit.SECONDS);

            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, text -> false);
            String text = received.toString(StandardCharsets.ISO_8859_1);
            Assertions.assertTrue(text.contains("SLOW-BODY"), text);
            Assertions.assertTrue(text.contains("HTTP/1.1 503 "), text);
            Assertions.assertFalse(text.contains("HTTP/1.1 101 "), text);
        }
    }

    @Test
    void malformedExtensionOfferIsRejectedAfterEarlierResponse() throws Exception {
        ListAppender<ILoggingEvent> accessLog = new ListAppender<>();
        accessLog.list = new CopyOnWriteArrayList<>();
        accessLog.start();
        Logger accessLogger = (Logger) LoggerFactory.getLogger(SPEC_NAME);
        accessLogger.addAppender(accessLog);
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.netty.access-logger.enabled", true,
            "micronaut.server.netty.access-logger.logger-name", SPEC_NAME,
            "micronaut.server.netty.access-logger.log-format", "%s %{user}r"));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/slow HTTP/1.1\r\nHost: localhost\r\n\r\n"
                + MALFORMED_OFFER);
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, text -> false);

            String text = received.toString(StandardCharsets.ISO_8859_1);
            int slow = text.indexOf("SLOW-BODY");
            Assertions.assertTrue(slow > 0, text);
            Assertions.assertTrue(text.indexOf("HTTP/1.1 400 ") > slow, text);
            UpgradeFilter filter = server.getApplicationContext().getBean(UpgradeFilter.class);
            Assertions.assertEquals(Optional.empty(), filter.completed.get(5, TimeUnit.SECONDS));
            Assertions.assertEquals(List.of("200 -", "400 alice"),
                accessLog.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        } finally {
            accessLogger.detachAppender(accessLog);
        }
    }

    @Test
    void unsentRejectionIsReportedAsFailure() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.idle-timeout", "1s",
            "micronaut.server.netty.child-options.SO_SNDBUF", 4096));
             Socket socket = new Socket()) {
            socket.setReceiveBufferSize(4096);
            socket.connect(new InetSocketAddress("localhost", server.getPort()));
            // the client never reads: the rejection is stuck behind the first response until the
            // idle timeout closes the connection
            send(socket, "GET /order/large HTTP/1.1\r\nHost: localhost\r\n\r\n" + MALFORMED_OFFER);
            UpgradeFilter filter = server.getApplicationContext().getBean(UpgradeFilter.class);
            Assertions.assertTrue(filter.completed.get(10, TimeUnit.SECONDS).isPresent());
        }
    }

    @Test
    void waitingDoesNotCountAsReadIdle() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.read-idle-timeout", "2s"));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            send(socket, "GET /order/gated HTTP/1.1\r\nHost: localhost\r\n\r\n" + UPGRADE);
            Routes routes = server.getApplicationContext().getBean(Routes.class);
            Assertions.assertTrue(routes.gateReached.await(5, TimeUnit.SECONDS));
            Assertions.assertTrue(server.getApplicationContext().getBean(UpgradeFilter.class).reached.await(5, TimeUnit.SECONDS));
            TimeUnit.MILLISECONDS.sleep(1500);
            routes.gate.tryEmitValue("SLOW-BODY");
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            readUntil(socket, received, WebSocketUpgradeResponseOrderTest::hasUpgradeHead);
            // longer than what was left of the timeout when the upgrade ran
            TimeUnit.MILLISECONDS.sleep(1000);
            assertEcho(socket, received);
        }
    }

    private static boolean hasUpgradeHead(String text) {
        int head = text.indexOf("HTTP/1.1 101 ");
        return head >= 0 && text.indexOf("\r\n\r\n", head) > 0;
    }

    private static void assertEcho(Socket socket, ByteArrayOutputStream received) throws IOException {
        int before = received.size();
        socket.getOutputStream().write(maskedTextFrame("hi"));
        socket.getOutputStream().flush();
        readUntil(socket, received, text -> text.indexOf(ECHO, before) >= 0);
        byte[] bytes = received.toByteArray();
        String text = received.toString(StandardCharsets.ISO_8859_1);
        int echo = text.indexOf(ECHO, before);
        Assertions.assertTrue(echo >= 2, text);
        // an unmasked text frame of the echo
        Assertions.assertEquals((byte) 0x81, bytes[echo - 2], text);
        Assertions.assertEquals((byte) ECHO.length(), bytes[echo - 1], text);
    }

    private static void send(Socket socket, String data) throws IOException {
        socket.getOutputStream().write(data.getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
    }

    private static void readUntil(Socket socket, ByteArrayOutputStream received, Predicate<String> done) throws IOException {
        InputStream in = socket.getInputStream();
        byte[] buf = new byte[4096];
        while (!done.test(received.toString(StandardCharsets.ISO_8859_1))) {
            int n;
            try {
                n = in.read(buf);
            } catch (SocketTimeoutException e) {
                throw new AssertionError("Timed out after: " + received.toString(StandardCharsets.ISO_8859_1), e);
            }
            if (n == -1) {
                break;
            }
            received.write(buf, 0, n);
        }
    }

    private static byte[] maskedTextFrame(String text) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        byte[] mask = {1, 2, 3, 4};
        byte[] frame = new byte[2 + mask.length + payload.length];
        frame[0] = (byte) 0x81;
        frame[1] = (byte) (0x80 | payload.length);
        System.arraycopy(mask, 0, frame, 2, mask.length);
        for (int i = 0; i < payload.length; i++) {
            frame[2 + mask.length + i] = (byte) (payload[i] ^ mask[i % mask.length]);
        }
        return frame;
    }

    @Controller("/order")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Routes {
        final CountDownLatch gateReached = new CountDownLatch(1);
        final Sinks.One<String> gate = Sinks.one();
        // not the shared scheduler, whose threads outlive this test
        final Scheduler delays = Schedulers.newSingle("websocket-upgrade-order-delays");

        @PreDestroy
        void close() {
            delays.dispose();
        }

        @Get(value = "/gated", produces = MediaType.TEXT_PLAIN)
        Mono<String> gated() {
            gateReached.countDown();
            return gate.asMono();
        }

        @Get(value = "/slow", produces = MediaType.TEXT_PLAIN)
        Mono<String> slow() {
            return Mono.delay(Duration.ofMillis(500), delays).map(i -> "SLOW-BODY");
        }

        @Get(value = "/large", produces = MediaType.TEXT_PLAIN)
        String large() {
            // below the high water mark of the channel, which stays writable
            return "x".repeat(50_000);
        }

        @Get(value = "/stream", produces = MediaType.TEXT_PLAIN)
        Flux<String> stream() {
            return Flux.interval(Duration.ZERO, Duration.ofMillis(200), delays).take(4).map(i -> "chunk" + i + ";");
        }
    }

    @ServerFilter("/order-ws")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class UpgradeFilter {
        final CountDownLatch reached = new CountDownLatch(1);
        final CompletableFuture<Optional<Throwable>> completed = new CompletableFuture<>();

        @RequestFilter
        void filter(ServerHttpRequest<?> request) {
            request.setAttribute("user", "alice");
            request.whenResponseCompleted(failure -> completed.complete(Optional.ofNullable(failure)));
            reached.countDown();
        }
    }

    @ServerWebSocket("/order-ws")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class EchoSocket {
        @OnMessage
        void onMessage(String message, WebSocketSession session) {
            session.sendSync("echo:" + message);
        }
    }
}
