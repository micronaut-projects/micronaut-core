package io.micronaut.http.server.netty;

import io.micronaut.buffer.netty.NettyByteBufferFactory;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.UpgradedHttpResponse;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.context.event.HttpRequestTerminatedEvent;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Flux;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A {@code 101} relayed by a route switches every HTTP/1.1 connection, also one of a listener that
 * accepts cleartext HTTP/2, and is answered with a {@code 502} on HTTP/2 and HTTP/3.
 */
class SwitchProtocolsListenerTest {
    private static final String SPEC_NAME = "SwitchProtocolsListenerTest";
    private static final String BODY = "x".repeat(8000);

    @ParameterizedTest
    @ValueSource(strings = {"1.1", "2.0", "2.0-legacy"})
    void http1ConnectionSwitches(String mode) throws Exception {
        Map<String, Object> config = new HashMap<>(Map.of("spec.name", SPEC_NAME));
        config.put("micronaut.server.http-version", mode.substring(0, 3));
        config.put("micronaut.server.netty.legacy-multiplex-handlers", mode.endsWith("legacy"));
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, config);
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            socket.setSoTimeout(5000);
            // a listener with only HTTP/1.1 does not wait for the body before it runs the route
            String body = mode.equals("1.1") ? "" : BODY;
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Type: text/plain\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            try {
                int b;
                while ((b = socket.getInputStream().read()) != -1) {
                    received.write(b);
                }
            } catch (SocketTimeoutException e) {
                received.writeBytes("<timeout>".getBytes(StandardCharsets.US_ASCII));
            }
            String text = received.toString(StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 101 "), text);
            assertTrue(text.endsWith("\r\n\r\nUPGRADED"), text);
            // the bytes of the client reach the upgraded response
            socket.getOutputStream().write("FROM-CLIENT".getBytes(StandardCharsets.US_ASCII));
            socket.shutdownOutput();
            assertEquals("FROM-CLIENT", recorder.sent.get(5, TimeUnit.SECONDS));
            recorder.assertTerminated(server, socket);
            recorder.assertCompleted(null);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void wrappedResponseIsRelayed(boolean mutable) throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            recorder.wrapper = upgraded -> {
                HttpResponse<?> wrapped = new HttpResponseWrapper<>(upgraded);
                return mutable ? wrapped.toMutableResponse() : wrapped;
            };
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            // the end of the relayed bytes is a half-close
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 101 "), text);
            assertTrue(text.endsWith("\r\n\r\nUPGRADED"), text);
            recorder.assertTerminated(server, socket);
            recorder.assertCompleted(null);
        }
    }

    @Test
    void aCompleteRelayOverTlsIsNotAbandoned() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "spec.name", SPEC_NAME,
                "micronaut.server.ssl.enabled", "true",
                "micronaut.server.ssl.build-self-signed", "true",
                "micronaut.server.ssl.port", "-1"));
             Socket socket = trustAll().createSocket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            // a TLS connection has no half-close: the end of the relayed bytes closes it
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.endsWith("\r\n\r\nUPGRADED"), text);
            recorder.assertCompleted(null);
            recorder.assertTerminated(server, socket);
        }
    }

    @Test
    void oneOfSeveralOfferedProtocolsIsSelected() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\n" +
                "Upgrade: example/1, other\r\nUpgrade: ECHO\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 101 "), text);
            assertTrue(text.endsWith("\r\n\r\nUPGRADED"), text);
        }
    }

    @ParameterizedTest
    @CsvSource({"Example/A,101", "example/a,502", "example,502"})
    void onlyTheNameOfAnOfferedProtocolIgnoresTheCase(String offered, int status) throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            server.getApplicationContext().getBean(Recorder.class).protocol = "example/A";
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nConnection: close\r\n" +
                "Upgrade: " + offered + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 " + status + " "), text);
        }
    }

    @Test
    void requestHeadersEditedForAProxyDoNotPreventTheSwitch() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            recorder.removeConnectionHeader = true;
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 101 "), text);
            assertTrue(text.endsWith("\r\n\r\nUPGRADED"), text);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"HTTP/1.0\r\nConnection: Upgrade\r\nUpgrade: echo", "HTTP/1.1\r\nConnection: close\r\nUpgrade: echo",
        // no protocol is offered, or only others
        "HTTP/1.1\r\nConnection: Upgrade\r\nConnection: close", "HTTP/1.1\r\nConnection: Upgrade\r\nConnection: close\r\nUpgrade: other, echo/2"})
    void requestThatCannotBeUpgradedIsAnsweredWithBadGateway(String head) throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch " + head + "\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.matches("(?s)HTTP/1\\.[01] 502 .*"), text);
            assertTrue(recorder.closed.await(5, TimeUnit.SECONDS), "the upgraded response was not closed");
            recorder.assertTerminated(server, socket);
        }
    }

    @Test
    void badGatewayClosesTheConnectionIfServerErrorsDo() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "spec.name", SPEC_NAME,
                "micronaut.server.netty.keep-alive-on-server-error", "false"));
             Socket socket = new Socket("localhost", server.getPort())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            // the request allows keep-alive: only the configuration ends the connection
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 502 "), text);
        }
    }

    @Test
    void bytesHandedOverBeforeAFailureAreLeftToTheUpgradedResponse() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            recorder.failBody = true;
            recorder.readLater = new CompletableFuture<>();
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getInputStream().readAllBytes();
            recorder.assertCompleted("expected in byteBody");
            // the upgraded response reads them on another thread, after the failure: they only end
            CloseableByteBody outbound = recorder.readLater.get(5, TimeUnit.SECONDS);
            assertEquals("", Flux.from(outbound.toByteArrayPublisher())
                .map(bytes -> new String(bytes, StandardCharsets.US_ASCII))
                .collect(Collectors.joining()).block(Duration.ofSeconds(5)));
            recorder.assertTerminated(server, socket);
        }
    }

    private static SSLSocketFactory trustAll() throws GeneralSecurityException {
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, InsecureTrustManagerFactory.INSTANCE.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    @ParameterizedTest
    @CsvSource({"send,false", "send,true", "body,false", "body,true"})
    void failureAfterTheSwitchClosesBothSides(String failure, boolean failClose) throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", SPEC_NAME));
             Socket socket = new Socket("localhost", server.getPort())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            recorder.failSend = failure.equals("send");
            recorder.failBody = failure.equals("body");
            recorder.failClose = failClose;
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("POST /listener/switch HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: echo\r\n" +
                "Content-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            // ends, instead of a timeout
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            assertTrue(text.startsWith("HTTP/1.1 101 "), text);
            assertTrue(recorder.closed.await(5, TimeUnit.SECONDS), "the upgraded response was not closed");
            // the client did not go away: the callbacks get the failure
            recorder.assertCompleted(recorder.failSend ? "expected in send" : "expected in byteBody");
            recorder.assertTerminated(server, socket);
        }
    }

    @ParameterizedTest
    @CsvSource({"h2,false", "h2,true", "h2-legacy,false", "h2-legacy,true", "h3,false", "h3,true"})
    void multiplexedConnectionIsAnsweredWithBadGateway(String mode, boolean failClose) throws Exception {
        Map<String, Object> config = new HashMap<>(Map.of(
            "spec.name", SPEC_NAME,
            "micronaut.server.http-version", "2.0",
            "micronaut.server.ssl.enabled", "true",
            "micronaut.server.ssl.build-self-signed", "true",
            "micronaut.http.client.alpn-modes", mode.substring(0, 2),
            "micronaut.http.client.read-timeout", "5s",
            "micronaut.http.client.ssl.insecure-trust-all-certificates", "true"));
        config.put("micronaut.server.netty.legacy-multiplex-handlers", mode.endsWith("legacy"));
        if (mode.equals("h3")) {
            config.put("micronaut.server.netty.listeners.a.family", "QUIC");
            config.put("micronaut.server.netty.listeners.a.port", "-1");
        } else {
            config.put("micronaut.server.ssl.port", "-1");
        }
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, config);
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURI())) {
            Recorder recorder = server.getApplicationContext().getBean(Recorder.class);
            recorder.failClose = failClose;
            // over HTTP/3 the client can fail when a response arrives before it sent the whole body
            String body = mode.equals("h3") ? "" : BODY;
            HttpClientResponseException e = assertThrows(HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.POST("/listener/switch", body).contentType(MediaType.TEXT_PLAIN_TYPE)));
            assertEquals(HttpStatus.BAD_GATEWAY, e.getStatus());
            assertTrue(recorder.closed.await(5, TimeUnit.SECONDS), "the upgraded response was not closed");
            recorder.assertTerminated(server, client);
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Recorder implements ApplicationEventListener<HttpRequestTerminatedEvent> {
        final List<String> terminated = new CopyOnWriteArrayList<>();
        final CountDownLatch terminatedLatch = new CountDownLatch(1);
        final CompletableFuture<String> sent = new CompletableFuture<>();
        final CountDownLatch closed = new CountDownLatch(1);
        volatile UnaryOperator<HttpResponse<?>> wrapper = UnaryOperator.identity();
        final CompletableFuture<Optional<Throwable>> completed = new CompletableFuture<>();
        final AtomicInteger abandoned = new AtomicInteger();
        volatile @Nullable CompletableFuture<CloseableByteBody> readLater;
        volatile boolean removeConnectionHeader;
        volatile String protocol = "echo";
        volatile boolean failSend;
        volatile boolean failBody;
        volatile boolean failClose;

        @Override
        public void onApplicationEvent(HttpRequestTerminatedEvent event) {
            terminated.add(event.getSource().getPath());
            terminatedLatch.countDown();
        }

        /**
         * The request is terminated once, also after its connection closed.
         */
        void assertTerminated(EmbeddedServer server, Closeable client) throws Exception {
            assertTrue(terminatedLatch.await(5, TimeUnit.SECONDS), "the request was not terminated");
            client.close();
            server.stop();
            assertEquals(List.of("/listener/switch"), terminated);
        }

        void assertCompleted(@Nullable String failure) throws Exception {
            assertEquals(failure, completed.get(5, TimeUnit.SECONDS).map(Throwable::getMessage).orElse(null));
            assertEquals(0, abandoned.get());
        }
    }

    @Controller("/listener")
    @Requires(property = "spec.name", value = SPEC_NAME)
    static class Routes {
        private final Recorder recorder;

        Routes(Recorder recorder) {
            this.recorder = recorder;
        }

        @Post("/switch")
        @Consumes(MediaType.ALL)
        @Produces(MediaType.ALL)
        HttpResponse<?> switchProtocols(ServerHttpRequest<?> request) {
            request.whenResponseCompleted(failure -> recorder.completed.complete(Optional.ofNullable(failure)));
            request.whenAbandoned(recorder.abandoned::incrementAndGet);
            if (recorder.removeConnectionHeader) {
                request.mutate().getHeaders().remove(HttpHeaders.CONNECTION).remove(HttpHeaders.UPGRADE);
            }
            return recorder.wrapper.apply(new EchoUpgrade(recorder));
        }
    }

    static final class EchoUpgrade extends HttpResponseWrapper<Object> implements UpgradedHttpResponse<Object> {
        private final Recorder recorder;
        private final CloseableByteBody body = ByteBodyFactory.createDefault(NettyByteBufferFactory.DEFAULT)
            .adapt("UPGRADED".getBytes(StandardCharsets.US_ASCII));

        EchoUpgrade(Recorder recorder) {
            super(HttpResponse.status(HttpStatus.SWITCHING_PROTOCOLS)
                .header(HttpHeaders.UPGRADE, recorder.protocol)
                .header(HttpHeaders.CONNECTION, "Upgrade"));
            this.recorder = recorder;
        }

        @Override
        public void send(CloseableByteBody outbound) {
            if (recorder.failSend) {
                throw new IllegalStateException("expected in send");
            }
            CompletableFuture<CloseableByteBody> readLater = recorder.readLater;
            if (readLater != null) {
                readLater.complete(outbound);
                return;
            }
            // read until the client ends its side: closing the body would close the connection
            Flux.from(outbound.toByteArrayPublisher())
                .map(bytes -> new String(bytes, StandardCharsets.US_ASCII))
                .collect(Collectors.joining())
                .subscribe(recorder.sent::complete, recorder.sent::completeExceptionally);
        }

        @Override
        public @Nullable String getProtocol() {
            return recorder.protocol;
        }

        @Override
        public ByteBody byteBody() {
            if (recorder.failBody) {
                throw new IllegalStateException("expected in byteBody");
            }
            return body;
        }

        @Override
        public void close() {
            body.close();
            recorder.closed.countDown();
            if (recorder.failClose) {
                throw new IllegalStateException("expected in close");
            }
        }
    }
}
