package io.micronaut.http.client.websocket

import io.micronaut.context.ApplicationContext
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnError
import io.micronaut.websocket.annotation.OnMessage
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class WebSocketHandshakeFailureCloseSpec extends Specification {

    static final AtomicInteger ON_ERROR_CALLS = new AtomicInteger()

    void 'connection is closed when the upgrade request cannot be sent'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': 'WebSocketHandshakeFailureCloseSpec'])
        def client = ctx.getBean(WebSocketClient)
        def server = new ServerSocket(0, 50, InetAddress.getByName('127.0.0.1'))
        server.soTimeout = 10000

        when:
        // java.net.URI parses 127.1 as a registry-based authority (getHost() == null), so the
        // connection is opened but netty cannot build the Host header of the upgrade request
        def future = Mono.from(client.connect(PlainClient, "ws://127.1:${server.localPort}/ws")).toFuture()
        def socket = server.accept()
        socket.soTimeout = 10000

        then:
        // the client must close the connection instead of leaving it open
        socket.inputStream.read() == -1

        when:
        future.get(10, TimeUnit.SECONDS)

        then:
        thrown ExecutionException

        cleanup:
        socket?.close()
        server.close()
        client.close()
        ctx.close()
    }

    void 'connection is closed when the handshake fails in the pipeline (#clientType.simpleName)'() {
        given:
        def ctx = ApplicationContext.run(['spec.name': 'WebSocketHandshakeFailureCloseSpec'])
        def client = ctx.getBean(WebSocketClient)
        def server = new ServerSocket(0, 50, InetAddress.getByName('127.0.0.1'))
        server.soTimeout = 10000
        ON_ERROR_CALLS.set(0)

        when:
        def future = Mono.from(client.connect(clientType, "ws://127.0.0.1:${server.localPort}/ws")).toFuture()
        def socket = server.accept()
        socket.soTimeout = 10000
        def key = readUpgradeKey(socket.inputStream)
        def accept = Base64.encoder.encodeToString(MessageDigest.getInstance('SHA-1')
                .digest((key + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').getBytes(StandardCharsets.US_ASCII)))
        // the client compression handler rejects the unknown extension and throws in the pipeline
        socket.outputStream.write(("HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n" +
                "Sec-WebSocket-Extensions: x-unknown-extension\r\n" +
                "\r\n").getBytes(StandardCharsets.US_ASCII))
        socket.outputStream.flush()

        then:
        drainUntilEof(socket.inputStream)

        when:
        future.get(10, TimeUnit.SECONDS)

        then:
        thrown ExecutionException
        // there is no session before the handshake completes, so @OnError is not called
        ON_ERROR_CALLS.get() == 0

        cleanup:
        socket?.close()
        server.close()
        client.close()
        ctx.close()

        where:
        clientType << [OnErrorWithSessionClient, OnErrorWithoutSessionClient, PlainClient]
    }

    private static String readUpgradeKey(InputStream input) {
        // read byte by byte so that nothing after the request head is buffered away
        String key = null
        def line = new StringBuilder()
        while (true) {
            int b = input.read()
            if (b == -1) {
                return key
            }
            if (b == '\n' as char) {
                def s = line.toString().trim()
                if (s.isEmpty()) {
                    return key
                }
                if (s.toLowerCase(Locale.ROOT).startsWith('sec-websocket-key:')) {
                    key = s.substring(s.indexOf(':') + 1).trim()
                }
                line.setLength(0)
            } else {
                line.append((char) b)
            }
        }
    }

    private static boolean drainUntilEof(InputStream input) {
        // the client may send a close frame before closing the connection
        byte[] buf = new byte[1024]
        while (true) {
            if (input.read(buf) == -1) {
                return true
            }
        }
    }

    @ClientWebSocket
    static class PlainClient {
        @OnMessage
        void onMessage(String text) {
        }
    }

    @ClientWebSocket
    static class OnErrorWithSessionClient {
        @OnMessage
        void onMessage(String text) {
        }

        @OnError
        void onError(WebSocketSession session, Throwable error) {
            ON_ERROR_CALLS.incrementAndGet()
        }
    }

    @ClientWebSocket
    static class OnErrorWithoutSessionClient {
        @OnMessage
        void onMessage(String text) {
        }

        @OnError
        void onError(Throwable error) {
            ON_ERROR_CALLS.incrementAndGet()
        }
    }
}
