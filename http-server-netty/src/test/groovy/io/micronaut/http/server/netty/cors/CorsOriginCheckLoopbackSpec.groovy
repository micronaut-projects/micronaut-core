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
import io.micronaut.http.annotation.SameOrigin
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
                ['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.any.allowed-origins': '*'], // a configuration of any origin does not allow it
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

    void "a request whose host host resolution rejects is refused"() {
        given: 'host resolution that rejects any host but app.test'
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.cors.localhost-pass-through': true,
               'micronaut.server.host-resolution.allowed-hosts': ['http://app\\.test(:\\d+)?']], false)

        expect: 'a page on localhost does not match the fallback of host resolution'
        status(origin: 'http://localhost', host: "127.0.0.1:${server.port}") == 403
        status(origin: 'https://localhost', host: "127.0.0.1:${server.port}") == 403

        and: 'a page whose name resolves to the server, as DNS rebinding makes it, is refused too'
        status(origin: "http://other.test:${server.port}", host: "other.test:${server.port}") == 403

        and: 'a request for an allowed host is accepted from its own origin'
        status(origin: "http://app.test:${server.port}", host: "app.test:${server.port}") == 200
    }

    void "a forwarded host of localhost is compared like any other"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.allow-xforwarded': true], false)

        expect:
        status(origin: 'http://localhost', host: "127.0.0.1:${server.port}", headers: ['X-Forwarded-Host': 'localhost']) == 200
        status(origin: 'http://localhost:3000', host: "127.0.0.1:${server.port}", headers: ['X-Forwarded-Host': 'localhost']) == 403
    }

    void "a request without the configured host header is refused, not compared with the server's own host"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.host-header': 'X-Forwarded-Host',
               'micronaut.server.allowed-hosts-on-loopback': ['backend.internal']])

        expect:
        status(origin: 'http://127.0.0.1', host: "127.0.0.1:${server.port}") == 403
        status(origin: "http://127.0.0.1:${server.port}", host: "127.0.0.1:${server.port}") == 403
        status(origin: 'http://app.test', host: 'backend.internal', headers: ['X-Forwarded-Host': 'app.test']) == 200
    }

    void "with only a protocol header configured, the origin is compared with the Host of the request"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.protocol-header': 'X-Forwarded-Proto'], false)

        expect:
        status(origin: 'https://app.test', host: 'app.test', headers: ['X-Forwarded-Proto': 'https']) == 200
        status(origin: 'https://localhost', host: 'app.test', headers: ['X-Forwarded-Proto': 'https']) == 403
        status(origin: "http://localhost:${server.port}", host: 'app.test') == 403
    }

    void "with only a port header configured, the public port wins over the port of the backend in the Host"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.port-header': 'X-Forwarded-Port'], false)

        expect:
        status(origin: 'https://app.test', host: 'app.test:8080', headers: ['X-Forwarded-Port': '443']) == 200
        status(origin: 'http://app.test:8080', host: 'app.test:8080', headers: ['X-Forwarded-Port': '443']) == 403
        status(origin: 'http://app.test:8080', host: 'app.test:8080') == 200
    }

    void "allowed-hosts applies to a request for localhost as well"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.cors.localhost-pass-through': true,
               'micronaut.server.host-resolution.allowed-hosts': ['http://app\\.test(:\\d+)?']] + extra, false)

        expect:
        status(origin: 'http://localhost', host: 'localhost') == 403
        status(origin: 'http://app.test', host: 'app.test') == 200

        where: 'the default resolver, and a subclass that resolves as it does'
        extra << [[:], ['spec.subclass': true]]
    }

    void "a subclass of the resolver that resolves as the default one gets the same results"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all', 'micronaut.server.cors.localhost-pass-through': true] + extra, false)

        expect:
        status(origin: 'http://localhost', host: 'localhost') == 200
        status(origin: 'http://localhost:3000', host: 'localhost') == 403

        where:
        extra << [[:], ['spec.subclass': true]]
    }

    void "a page on the http listener of a server that also listens on https is its own origin"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.port': -1,
               'micronaut.server.ssl.enabled': true,
               'micronaut.server.ssl.port': -1,
               'micronaut.server.ssl.build-self-signed': true,
               'micronaut.server.dual-protocol': true])
        int httpPort = (server.boundPorts - server.port).first()

        expect: 'the scheme is that of the connection, not the https the server reports'
        status(port: httpPort, origin: "http://127.0.0.1:${httpPort}", host: "127.0.0.1:${httpPort}") == 200
        status(port: httpPort, origin: "http://127.0.0.1:3000", host: "127.0.0.1:${httpPort}") == 403
    }

    void "a route's own configuration of any origin comes before a global configuration that names the origin"() {
        given:
        start(['micronaut.server.cors.enabled': true,
               'micronaut.server.cors.configurations.partner.allowed-origins': ['https://partner.test']], false)

        expect: 'the route allows any origin itself, which does not open it, and the global configuration is not its own'
        status(origin: 'https://partner.test', host: 'app.test', path: '/check-route-any') == 403
        status(origin: 'https://app.test', host: 'app.test', path: '/check-route-any') == 200
    }

    void "a same-origin request with the opaque origin to a route that is not checked meets the drive-by localhost protection"() {
        given: 'only annotated routes are checked, on a server bound to every interface'
        start(['micronaut.server.cors.origin-check': 'annotated'], false)

        expect:
        status(origin: 'null', host: "localhost:${server.port}", headers: ['Sec-Fetch-Site': 'same-origin']) == 403
        status(origin: 'null', host: "localhost:${server.port}", headers: ['Sec-Fetch-Site': 'same-origin'], path: '/check-route-any') == 200
    }

    void "a subclass of the resolver that resolves the host itself is followed"() {
        given:
        start(['micronaut.server.cors.origin-check': 'all', 'spec.canonical': true], false)

        expect:
        status(origin: 'https://canonical.test', host: 'backend.internal') == 200
        status(origin: 'https://backend.internal', host: 'backend.internal') == 403
    }

    void "a subclass of the resolver that answers the server's own host on purpose is followed"() {
        given: 'a resolver that always answers the host of the server, and a request without the configured host header'
        start(['micronaut.server.cors.origin-check': 'all',
               'micronaut.server.host-resolution.host-header': 'X-Forwarded-Host',
               'spec.embedded': true])

        expect: 'the answer equals the fallback of the default resolver, and is followed'
        status(origin: "http://127.0.0.1:${server.port}", host: "127.0.0.1:${server.port}") == 200
        status(origin: 'http://127.0.0.1:3000', host: "127.0.0.1:${server.port}") == 403
    }

    void "the WebSocket handshake to a server bound to loopback is checked"() {
        given:
        start([:])

        expect:
        handshake(OTHER_LOCAL_ORIGIN).startsWith('HTTP/1.1 403 ')
        handshake("http://127.0.0.1:${server.port}").startsWith('HTTP/1.1 101 ')
    }

    void "a @SameOrigin WebSocket on a public bind is checked"() {
        given:
        start([:], false)

        expect:
        handshake('http://attacker.test', '/check-same-origin-ws', 'app.test').startsWith('HTTP/1.1 403 ')
        handshake('http://app.test', '/check-same-origin-ws', 'app.test').startsWith('HTTP/1.1 101 ')
        handshake('http://attacker.test', '/check-loopback-ws', 'app.test').startsWith('HTTP/1.1 101 ')
    }

    private String handshake(String origin, String path = '/check-loopback-ws', String host = null) {
        Socket socket = new Socket("127.0.0.1", server.port)
        try {
            socket.soTimeout = 10_000
            socket.outputStream.write(("GET ${path} HTTP/1.1\r\nHost: ${host ?: "127.0.0.1:${server.port}"}\r\n" +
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
        Socket socket = new Socket("127.0.0.1", (int) (args.port ?: server.port))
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
    @SameOrigin
    @ServerWebSocket('/check-same-origin-ws')
    static class SameOriginWebSocket {
        @OnMessage
        String onMessage(String message) {
            return message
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

    @Requires(property = 'spec.name', value = 'CorsOriginCheckLoopbackSpec')
    @SameOrigin
    @io.micronaut.http.server.cors.CrossOrigin
    @Controller('/check-route-any')
    static class RouteAnyController {
        @Post
        @Consumes(MediaType.TEXT_PLAIN)
        String post(@Body String body) {
            return 'ok'
        }
    }

    @Requires(property = 'spec.canonical', value = 'true')
    @io.micronaut.context.annotation.Replaces(io.micronaut.http.server.util.DefaultHttpHostResolver)
    @jakarta.inject.Singleton
    static class CanonicalResolver extends io.micronaut.http.server.util.DefaultHttpHostResolver {
        CanonicalResolver(io.micronaut.http.server.HttpServerConfiguration serverConfiguration,
                          io.micronaut.context.BeanProvider<EmbeddedServer> embeddedServer) {
            super(serverConfiguration, embeddedServer)
        }

        @Override
        String resolve(io.micronaut.http.HttpRequest request) {
            return 'https://canonical.test'
        }
    }

    @Requires(property = 'spec.embedded', value = 'true')
    @io.micronaut.context.annotation.Replaces(io.micronaut.http.server.util.DefaultHttpHostResolver)
    @jakarta.inject.Singleton
    static class EmbeddedHostResolver extends io.micronaut.http.server.util.DefaultHttpHostResolver {
        EmbeddedHostResolver(io.micronaut.http.server.HttpServerConfiguration serverConfiguration,
                             io.micronaut.context.BeanProvider<EmbeddedServer> embeddedServer) {
            super(serverConfiguration, embeddedServer)
        }

        @Override
        String resolve(io.micronaut.http.HttpRequest request) {
            return getEmbeddedHost()
        }
    }

    @Requires(property = 'spec.subclass', value = 'true')
    @io.micronaut.context.annotation.Replaces(io.micronaut.http.server.util.DefaultHttpHostResolver)
    @jakarta.inject.Singleton
    static class SubclassResolver extends io.micronaut.http.server.util.DefaultHttpHostResolver {
        SubclassResolver(io.micronaut.http.server.HttpServerConfiguration serverConfiguration,
                         io.micronaut.context.BeanProvider<EmbeddedServer> embeddedServer) {
            super(serverConfiguration, embeddedServer)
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
