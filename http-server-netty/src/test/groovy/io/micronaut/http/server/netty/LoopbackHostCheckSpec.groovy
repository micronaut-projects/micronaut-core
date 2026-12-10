package io.micronaut.http.server.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.socket.SocketUtils
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.context.event.HttpRequestReceivedEvent
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Error
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.ServerWebSocket
import io.netty.bootstrap.Bootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioSocketChannel
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http2.DefaultHttp2Connection
import io.netty.handler.codec.http2.HttpConversionUtil
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandlerBuilder
import io.netty.handler.codec.http2.InboundHttp2ToHttpAdapterBuilder
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A listener bound to a loopback address answers only the hosts that name this machine, so that a page of another
 * site cannot reach it under a name that resolves to 127.0.0.1 (DNS rebinding).
 */
class LoopbackHostCheckSpec extends Specification {

    static final String SPEC_NAME = 'LoopbackHostCheckSpec'

    @AutoCleanup
    EmbeddedServer server

    private void start(Map<String, Object> properties) {
        server = ApplicationContext.run(EmbeddedServer, ['spec.name': SPEC_NAME] + properties)
        server.applicationContext.getBean(CountingFilter).count.set(0)
        server.applicationContext.getBean(ReceivedListener).count.set(0)
    }

    def 'a loopback listener refuses a rebound host before the filters run: #host'() {
        given:
        start('micronaut.server.host': '127.0.0.1')

        when:
        def response = http1('GET', '/loopback-host', host)

        then:
        response.startsWith('HTTP/1.1 421 ')
        response.toLowerCase(Locale.ROOT).contains('cache-control: no-store')
        server.applicationContext.getBean(CountingFilter).count.get() == 0
        server.applicationContext.getBean(ReceivedListener).count.get() == 0

        where:
        host << ['attacker.example', 'attacker.example:8080', 'localhost.attacker.example', '128.0.0.1', '10.0.0.1',
                 'not a host', '[::2]', '[abc.de]', '[abc.de]:8080']
    }

    def 'a loopback listener answers the loopback names: #host'() {
        given:
        start('micronaut.server.host': '127.0.0.1')

        when:
        def response = http1('GET', '/loopback-host', host.replace('PORT', server.port.toString()))

        then:
        response.startsWith('HTTP/1.1 200 ')
        response.endsWith('ok')

        where:
        host << ['localhost:PORT', 'LOCALHOST', 'localhost.', 'app.localhost:PORT', '127.0.0.1:PORT', '127.1.2.3',
                 '[::1]:PORT', '[::ffff:127.0.0.1]']
    }

    def 'a request the server cannot route is refused before the error handlers run: #target'() {
        given:
        start('micronaut.server.host': '127.0.0.1')

        when:
        def response = http1Raw("GET $target HTTP/1.1\r\nHost: attacker.example\r\nConnection: close\r\n\r\n")

        then:
        response.startsWith('HTTP/1.1 421 ')
        !response.contains('app error handler')
        server.applicationContext.getBean(CountingFilter).count.get() == 0
        server.applicationContext.getBean(ReceivedListener).count.get() == 0

        where:
        target << ['/x/%zz', '/loopback-host?a=|', '/loopback-host/{x}']
    }

    def 'a request whose head is too long is answered without the error handlers'() {
        given:
        start('micronaut.server.host': '127.0.0.1')

        when:
        def response = http1Raw("GET /loopback-host?${'a' * 5000} HTTP/1.1\r\nHost: attacker.example\r\nConnection: close\r\n\r\n")

        then:
        response ==~ /(?s)HTTP\/1\.[01] 413 .*/
        response.toLowerCase(Locale.ROOT).contains('cache-control: no-store')
        !response.contains('app error handler')
        server.applicationContext.getBean(CountingFilter).count.get() == 0
    }

    def 'a connection from a PROXY protocol proxy is not checked'() {
        given:
        start('micronaut.server.host': '127.0.0.1', 'micronaut.server.netty.proxy-protocol': true)

        expect:
        http1Raw("PROXY TCP4 10.0.0.1 127.0.0.1 1234 ${server.port}\r\nGET /loopback-host HTTP/1.1\r\nHost: app.example\r\nConnection: close\r\n\r\n")
            .startsWith('HTTP/1.1 200 ')
    }

    def 'the hosts of explicit listeners are answered'() {
        given:
        def configuration = new io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration()
        def listener = new io.micronaut.http.server.netty.configuration.NettyHttpServerConfiguration.NettyListenerConfiguration('devbox')
        listener.host = 'DevBox.Test'
        configuration.listeners = [listener]
        configuration.host = '0.0.0.0'
        configuration.allowedHostsOnLoopback = ['other.test', 'http://not-a-host']

        expect:
        configuration.loopbackHostNames.contains('devbox.test')
        configuration.loopbackHostNames.contains('other.test')
        !configuration.loopbackHostNames.contains('0.0.0.0')
    }

    def 'two Host headers are refused'() {
        given:
        start('micronaut.server.host': '127.0.0.1')

        expect:
        http1Raw("GET /loopback-host HTTP/1.1\r\nHost: localhost\r\nHost: attacker.example\r\nConnection: close\r\n\r\n").startsWith('HTTP/1.1 4')
    }

    def 'a listener bound to localhost is checked too'() {
        given:
        start('micronaut.server.host': 'localhost')

        expect:
        http1('GET', '/loopback-host', 'attacker.example').startsWith('HTTP/1.1 421 ')
        http1('GET', '/loopback-host', 'localhost').startsWith('HTTP/1.1 200 ')
    }

    def 'a wildcard listener is not checked'() {
        given:
        start([:])

        expect:
        http1('GET', '/loopback-host', 'attacker.example').startsWith('HTTP/1.1 200 ')
    }

    def 'the configured hosts are answered'() {
        given:
        start('micronaut.server.host': '127.0.0.1', 'micronaut.server.allowed-hosts-on-loopback': ['MyApp.Test', '192.168.1.10'])

        expect:
        http1('GET', '/loopback-host', 'myapp.test:8080').startsWith('HTTP/1.1 200 ')
        http1('GET', '/loopback-host', '192.168.1.10').startsWith('HTTP/1.1 200 ')
        http1('GET', '/loopback-host', 'other.test').startsWith('HTTP/1.1 421 ')
    }

    def 'the check can be turned off'() {
        given:
        start('micronaut.server.host': '127.0.0.1', 'micronaut.server.loopback-host-check': false)

        expect:
        http1('GET', '/loopback-host', 'attacker.example').startsWith('HTTP/1.1 200 ')
    }

    def 'a WebSocket handshake with a rebound host is refused'() {
        given:
        start('micronaut.server.host': '127.0.0.1')
        def upgrade = { String host ->
            http1Raw("GET /loopback-host-ws HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nOrigin: http://$host\r\n\r\n")
        }

        expect:
        upgrade('attacker.example').startsWith('HTTP/1.1 421 ')
        upgrade("localhost:$server.port").startsWith('HTTP/1.1 101 ')
        server.applicationContext.getBean(CountingFilter).count.get() == 1
    }

    def 'the :authority of an HTTP/2 request is checked: #authority'() {
        given:
        start('micronaut.server.host': '127.0.0.1', 'micronaut.server.http-version': '2.0')

        when:
        FullHttpResponse response = http2(authority.replace('PORT', server.port.toString()))

        then:
        response.status().code() == status
        response.headers().get(HttpHeaderNames.CACHE_CONTROL) == (status == 421 ? 'no-store' : null)

        cleanup:
        response?.release()

        where:
        authority        | status
        'attacker.example' | 421
        'localhost:PORT' | 200
    }

    def 'the HTTP to HTTPS redirect of a loopback listener is not answered for a rebound host'() {
        given:
        int sslPort = SocketUtils.findAvailableTcpPort()
        start('micronaut.server.host': '127.0.0.1',
            'micronaut.server.port': -1,
            'micronaut.server.dual-protocol': true,
            'micronaut.server.http-to-https-redirect': true,
            'micronaut.server.ssl.enabled': true,
            'micronaut.server.ssl.port': sslPort,
            'micronaut.server.ssl.build-self-signed': true)
        int httpPort = (server.boundPorts - server.port).first()

        when:
        String refused = http1Raw("GET /loopback-host HTTP/1.1\r\nHost: attacker.example\r\nConnection: close\r\n\r\n", httpPort)
        String redirected = http1Raw("GET /loopback-host HTTP/1.1\r\nHost: localhost:$httpPort\r\nConnection: close\r\n\r\n", httpPort)

        then:
        refused.startsWith('HTTP/1.1 421 ')
        !refused.toLowerCase(Locale.ROOT).contains('location:')
        redirected.startsWith('HTTP/1.1 308 ')
        locationOf(redirected) == "https://localhost:$sslPort/loopback-host"
    }

    def 'the :authority of an HTTP/3 request is checked'() {
        given:
        start('micronaut.server.ssl.enabled': true,
            'micronaut.server.ssl.build-self-signed': true,
            'micronaut.server.netty.listeners.a.family': 'QUIC',
            'micronaut.server.netty.listeners.a.host': '127.0.0.1',
            'micronaut.server.netty.listeners.a.port': -1,
            'micronaut.http.client.alpn-modes': ['h3'],
            'micronaut.http.client.ssl.insecure-trust-all-certificates': true)
        def client = server.applicationContext.createBean(HttpClient, new URI("https://127.0.0.1:$server.port"))

        when:
        client.toBlocking().exchange(HttpRequest.GET('/loopback-host').header(HttpHeaders.HOST, 'attacker.example'), String)

        then:
        def e = thrown(HttpClientResponseException)
        e.status == HttpStatus.MISDIRECTED_REQUEST
        e.response.header(HttpHeaders.CACHE_CONTROL) == 'no-store'
        server.applicationContext.getBean(CountingFilter).count.get() == 0

        when:
        String answered = client.toBlocking().retrieve(HttpRequest.GET('/loopback-host'))

        then:
        answered == 'ok'

        cleanup:
        client?.close()
    }

    private static String locationOf(String response) {
        String line = response.readLines().find { it.toLowerCase(Locale.ROOT).startsWith('location:') }
        return line == null ? null : line.substring(line.indexOf(':') + 1).trim()
    }

    private String http1(String method, String path, String host) {
        return http1Raw("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n")
    }

    private String http1Raw(String request, int port = server.port) {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)
        try {
            socket.soTimeout = 10_000
            socket.outputStream.write(request.getBytes(StandardCharsets.ISO_8859_1))
            socket.outputStream.flush()
            def response = new ByteArrayOutputStream()
            def buffer = new byte[4096]
            int n
            try {
                while ((n = socket.inputStream.read(buffer)) > 0) {
                    response.write(buffer, 0, n)
                    // an accepted upgrade keeps the connection open
                    if (response.toString(StandardCharsets.ISO_8859_1).startsWith('HTTP/1.1 101 ') && response.toString(StandardCharsets.ISO_8859_1).contains('\r\n\r\n')) {
                        break
                    }
                }
            } catch (SocketTimeoutException ignored) {
            }
            return response.toString(StandardCharsets.ISO_8859_1)
        } finally {
            socket.close()
        }
    }

    /**
     * A request over HTTP/2 with prior knowledge. The HTTP/1 Host header is sent as the :authority pseudo-header.
     */
    private FullHttpResponse http2(String authority) {
        def group = new NioEventLoopGroup(1)
        try {
            def future = new CompletableFuture<FullHttpResponse>()
            Channel channel = new Bootstrap()
                .group(group)
                .channel(NioSocketChannel)
                .remoteAddress(InetAddress.getLoopbackAddress(), server.port)
                .handler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        def connection = new DefaultHttp2Connection(false)
                        ch.pipeline()
                            .addLast(new HttpToHttp2ConnectionHandlerBuilder()
                                .connection(connection)
                                .frameListener(new InboundHttp2ToHttpAdapterBuilder(connection).maxContentLength(100_000).build())
                                .build())
                            .addLast(new SimpleChannelInboundHandler<FullHttpResponse>() {
                                @Override
                                protected void channelRead0(ChannelHandlerContext ctx, FullHttpResponse msg) {
                                    future.complete(msg.retain())
                                }

                                @Override
                                void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                                    future.completeExceptionally(cause)
                                }
                            })
                    }
                })
                .connect().sync().channel()
            def request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, '/loopback-host')
            request.headers().set(HttpHeaderNames.HOST, authority)
            request.headers().set(HttpConversionUtil.ExtensionHeaderNames.SCHEME.text(), 'http')
            channel.writeAndFlush(request).sync()
            try {
                return future.get(10, TimeUnit.SECONDS)
            } finally {
                channel.close()
            }
        } finally {
            group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Controller('/loopback-host')
    static class LoopbackHostController {
        @Get(produces = 'text/plain')
        String index(HttpRequest<?> request) {
            return 'ok'
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Controller('/loopback-host-errors')
    static class ErrorController {
        @Error(global = true)
        String error(HttpRequest<?> request, Throwable e) {
            return 'app error handler'
        }

        @Error(global = true, status = HttpStatus.REQUEST_ENTITY_TOO_LARGE)
        String tooLarge() {
            return 'app error handler'
        }

        @Error(global = true, status = HttpStatus.BAD_REQUEST)
        String badRequest() {
            return 'app error handler'
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Singleton
    static class ReceivedListener implements ApplicationEventListener<HttpRequestReceivedEvent> {
        final AtomicInteger count = new AtomicInteger()

        @Override
        void onApplicationEvent(HttpRequestReceivedEvent event) {
            count.incrementAndGet()
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerWebSocket('/loopback-host-ws')
    static class LoopbackHostWebSocket {
        @OnMessage
        String onMessage(String message) {
            return message
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/**')
    @Singleton
    static class CountingFilter {
        final AtomicInteger count = new AtomicInteger()

        @RequestFilter
        void filter(HttpRequest<?> request) {
            count.incrementAndGet()
        }
    }
}
