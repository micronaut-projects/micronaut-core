package io.micronaut.http.server.netty.http2

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification
import spock.lang.Timeout

import java.net.Proxy
import java.net.ProxySelector
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class Http3ProxySpec extends Specification {

    def 'an HTTP/3 client with a configured proxy does not connect to the target directly'() {
        given:
        def serverCtx = ApplicationContext.run([
                'spec.name'                                : 'Http3ProxySpec',
                'micronaut.server.ssl.enabled'             : true,
                'micronaut.server.ssl.buildSelfSigned'     : true,
                'micronaut.server.netty.listeners.a.family': 'QUIC',
                'micronaut.server.netty.listeners.a.port'  : -1,
        ])
        def server = serverCtx.getBean(EmbeddedServer)
        server.start()
        // a proxy that accepts TCP connections but never answers. QUIC can't go through it.
        def proxy = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def clientCtx = ApplicationContext.run([
                'micronaut.http.client.alpn-modes'                         : ['h3'],
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.read-timeout'                       : '10s',
                'micronaut.http.client.proxy-type'                         : 'http',
                'micronaut.http.client.proxy-address'                      : "127.0.0.1:${proxy.localPort}",
        ])
        def client = clientCtx.createBean(HttpClient, server.URI)
        def controller = serverCtx.getBean(TargetController)

        when:
        client.toBlocking().retrieve('/h3-proxy')

        then:
        def e = thrown HttpClientException
        e.message.contains('proxy')
        controller.hits.get() == 0

        cleanup:
        client?.close()
        clientCtx?.close()
        proxy?.close()
        server?.close()
        serverCtx?.close()
    }

    def 'an HTTP/3 client follows the proxy selector decision'() {
        given:
        def serverCtx = ApplicationContext.run([
                'spec.name'                                : 'Http3ProxySpec',
                'micronaut.server.ssl.enabled'             : true,
                'micronaut.server.ssl.buildSelfSigned'     : true,
                'micronaut.server.netty.listeners.a.family': 'QUIC',
                'micronaut.server.netty.listeners.a.port'  : -1,
        ])
        def server = serverCtx.getBean(EmbeddedServer)
        server.start()
        def proxy = new ServerSocket(0, 50, InetAddress.loopbackAddress)
        def proxyAddress = proxy.localSocketAddress
        def selected = direct ? Proxy.NO_PROXY : new Proxy(Proxy.Type.HTTP, proxyAddress)
        def configuration = new DefaultHttpClientConfiguration()
        configuration.alpnModes = ['h3']
        configuration.sslConfiguration.insecureTrustAllCertificates = true
        configuration.readTimeout = java.time.Duration.ofSeconds(10)
        configuration.proxySelector = new ProxySelector() {
            @Override
            List<Proxy> select(URI uri) {
                return [selected]
            }

            @Override
            void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            }
        }
        def client = HttpClient.create(server.URL, configuration)
        def controller = serverCtx.getBean(TargetController)

        when:
        def result = null
        Exception error = null
        try {
            result = client.toBlocking().retrieve('/h3-proxy')
        } catch (HttpClientException ex) {
            error = ex
        }

        then:
        if (direct) {
            assert result == 'ok'
            assert controller.hits.get() == 1
        } else {
            assert error != null
            assert error.message.contains('proxy')
            assert controller.hits.get() == 0
        }

        cleanup:
        client?.close()
        proxy?.close()
        server?.close()
        serverCtx?.close()

        where:
        direct << [true, false]
    }

    @Controller('/h3-proxy')
    @Requires(property = 'spec.name', value = 'Http3ProxySpec')
    static class TargetController {
        final AtomicInteger hits = new AtomicInteger()

        @Get
        String index() {
            hits.incrementAndGet()
            return 'ok'
        }
    }
}
