package io.micronaut.http.server.netty.cors

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.server.annotation.PreMatching
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.ServerWebSocket
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets

/**
 * The default {@code micronaut.server.cors.origin-check}, {@code localhost}: a server bound to the loopback interface,
 * as in development mode, accepts a request with an origin only from its own origin, not from another port of the same
 * machine, unless a CORS configuration allows the origin by name. A server bound to every interface is not checked.
 * Whether the listener is bound to loopback is what the Netty server reports, so this is not part of the server TCK.
 */
class CorsOriginCheckLoopbackSpec extends Specification {

    static final String OTHER_LOCAL_ORIGIN = 'http://localhost:3000'

    @AutoCleanup
    EmbeddedServer server

    private void start(Map<String, Object> config, boolean loopback = true) {
        Map<String, Object> properties = ['spec.name': 'CorsOriginCheckLoopbackSpec'] + config
        if (loopback) {
            properties['micronaut.server.host'] = '127.0.0.1'
        }
        server = ApplicationContext.run(EmbeddedServer, properties)
    }

    void "a server bound to loopback accepts its own origin"() {
        given:
        start([:])

        expect:
        status(origin: "http://127.0.0.1:${server.port}") == 200
        status(origin: "http://localhost:${server.port}", host: "localhost:${server.port}") == 200
    }

    void "a server bound to loopback refuses another port of the machine"() {
        given:
        start(config)

        expect:
        status(origin: OTHER_LOCAL_ORIGIN) == 403

        where:
        config << [
                [:],
                ['micronaut.server.cors.enabled': true], // a configuration of any origin does not allow it
        ]
    }

    void "the origin check of a loopback server is answered with no-store"() {
        given:
        start([:])

        expect:
        response(origin: OTHER_LOCAL_ORIGIN).toLowerCase(Locale.ROOT).contains('cache-control: no-store')
    }

    void "a server bound to loopback accepts another port of the machine when #description"() {
        given:
        start(config)

        expect:
        status(origin: OTHER_LOCAL_ORIGIN) == 200

        where:
        description                       | config
        'a configuration names it'        | ['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.web.allowed-origins': [OTHER_LOCAL_ORIGIN]]
        'localhost pass-through is set'   | ['micronaut.server.cors.localhost-pass-through': true]
        'only annotated routes are checked' | ['micronaut.server.cors.origin-check': 'annotated']
    }

    void "a server bound to every interface is not checked"() {
        given:
        start([:], false)

        expect:
        status(origin: OTHER_LOCAL_ORIGIN) == 200
    }

    void "a filter that replaces the request does not turn the check off"() {
        given: 'a pre-matching filter that changes the URI, so that the filters continue with a wrapper'
        start(['spec.rewrite': true])

        expect:
        status(origin: OTHER_LOCAL_ORIGIN, path: '/check-loopback/alias') == 403
        status(origin: "http://127.0.0.1:${server.port}", path: '/check-loopback/alias') == 200
    }

    void "a same-origin request with the opaque origin is accepted only when the browser marks it same-origin"() {
        given:
        start([:])

        expect:
        status(origin: 'null', headers: ['Sec-Fetch-Site': 'same-origin']) == 200
        status(origin: 'null', headers: ['Sec-Fetch-Site': 'cross-site']) == 403
        status(origin: 'null') == 403
    }

    void "the first refusal is logged at WARN level with a hint, the next ones at DEBUG"() {
        given:
        start([:])
        def logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(io.micronaut.http.server.cors.CorsFilter)
        def events = new java.util.concurrent.CopyOnWriteArrayList<ch.qos.logback.classic.spi.ILoggingEvent>()
        def appender = new ch.qos.logback.core.AppenderBase<ch.qos.logback.classic.spi.ILoggingEvent>() {
            @Override
            protected void append(ch.qos.logback.classic.spi.ILoggingEvent event) {
                events.add(event)
            }
        }
        appender.start()
        logger.addAppender(appender)

        when:
        status(origin: OTHER_LOCAL_ORIGIN)
        status(origin: OTHER_LOCAL_ORIGIN)

        then:
        def warnings = events.findAll { it.level == ch.qos.logback.classic.Level.WARN }
        warnings.size() == 1
        warnings[0].formattedMessage.contains(OTHER_LOCAL_ORIGIN)
        warnings[0].formattedMessage.contains('allowed-origins')
        warnings[0].formattedMessage.contains('origin-check')

        cleanup:
        logger.detachAppender(appender)
    }

    void "a host that host resolution rejects is compared as the request names it, not as the localhost fallback"() {
        given: 'host resolution that falls back to http://localhost for any host but app.test'
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.allowed-hosts': ['http://app\\.test(:\\d+)?']], false)

        expect: 'a page on localhost does not match a request for another host'
        status(origin: 'http://localhost', host: "127.0.0.1:${server.port}") == 403
        status(origin: "http://localhost:${server.port}", host: "127.0.0.1:${server.port}") == 403

        and: 'a same-origin request is accepted, whether host resolution allows its host or not'
        status(origin: 'http://localhost', host: 'localhost') == 200
        status(origin: "http://127.0.0.1:${server.port}", host: "127.0.0.1:${server.port}") == 200
        status(origin: "http://app.test:${server.port}", host: "app.test:${server.port}") == 200
    }

    void "the WebSocket handshake to a server bound to loopback is checked"() {
        given:
        start([:])

        expect:
        handshake(OTHER_LOCAL_ORIGIN).startsWith('HTTP/1.1 403 ')
        handshake("http://127.0.0.1:${server.port}").startsWith('HTTP/1.1 101 ')
    }

    private String handshake(String origin) {
        Socket socket = new Socket("127.0.0.1", server.port)
        try {
            socket.soTimeout = 10_000
            socket.outputStream.write(("GET /check-loopback-ws HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n" +
                "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                "Sec-WebSocket-Version: 13\r\nOrigin: ${origin}\r\n\r\n").getBytes(StandardCharsets.US_ASCII))
            socket.outputStream.flush()
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.US_ASCII))
            return reader.readLine()
        } finally {
            socket.close()
        }
    }

    private int status(Map args) {
        String line = response(args).readLines().first()
        return Integer.parseInt(line.split(' ')[1])
    }

    private String response(Map args) {
        String path = args.path ?: '/check-loopback'
        String host = args.host ?: "127.0.0.1:${server.port}"
        Map<String, String> headers = args.headers ?: [:]
        String body = 'x'
        StringBuilder request = new StringBuilder()
        request.append("POST ${path} HTTP/1.1\r\n")
        request.append("Host: ${host}\r\n")
        request.append("Origin: ${args.origin}\r\n")
        headers.each { k, v -> request.append(k).append(": ").append(v).append("\r\n") }
        request.append("Content-Type: text/plain\r\n")
        request.append("Content-Length: ${body.length()}\r\n")
        request.append("Connection: close\r\n\r\n")
        request.append(body)
        Socket socket = new Socket("127.0.0.1", server.port)
        try {
            socket.soTimeout = 10_000
            socket.outputStream.write(request.toString().getBytes(StandardCharsets.US_ASCII))
            socket.outputStream.flush()
            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.US_ASCII))
            StringBuilder head = new StringBuilder()
            String line
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                head.append(line).append('\n')
            }
            return head.toString()
        } finally {
            socket.close()
        }
    }

    @Requires(property = 'spec.name', value = 'CorsOriginCheckLoopbackSpec')
    @Controller('/check-loopback')
    static class LoopbackController {
        @Post
        @Consumes(MediaType.TEXT_PLAIN)
        String post(@Body String body) {
            return 'ok'
        }
    }

    @Requires(property = 'spec.name', value = 'CorsOriginCheckLoopbackSpec')
    @ServerWebSocket('/check-loopback-ws')
    static class LoopbackWebSocket {
        @OnMessage
        String onMessage(String message) {
            return message
        }
    }

    @Requires(property = 'spec.rewrite', value = 'true')
    @ServerFilter('/check-loopback/alias')
    static class RewriteFilter {
        @PreMatching
        @RequestFilter
        void rewrite(MutableHttpRequest<?> request) {
            request.uri(URI.create('/check-loopback'))
        }
    }
}
