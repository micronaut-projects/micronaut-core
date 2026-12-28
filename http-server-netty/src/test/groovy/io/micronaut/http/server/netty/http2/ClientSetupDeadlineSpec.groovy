package io.micronaut.http.server.netty.http2

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.http.server.netty.NettyHttpRequest
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

/**
 * The client closes connections whose setup does not finish in time. A connection that did finish
 * its setup must not be affected by that deadline.
 */
@Timeout(60)
class ClientSetupDeadlineSpec extends Specification {

    @Unroll
    def "an established #name connection stays usable after the setup deadline"() {
        given:
        def serverCtx = ApplicationContext.run(['spec.name': 'ClientSetupDeadlineSpec'] + serverConfig)
        def server = serverCtx.getBean(EmbeddedServer)
        server.start()
        def clientCtx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.read-timeout'                       : '2s',
        ] + clientConfig)
        def client = clientCtx.createBean(HttpClient, server.URI)

        when:
        def first = client.toBlocking().retrieve("/setup-deadline")
        Thread.sleep(2500)
        def second = client.toBlocking().retrieve("/setup-deadline")

        then: 'both requests used the same connection'
        first.contains(channel)
        first == second

        cleanup:
        client.close()
        clientCtx.close()
        server.close()
        serverCtx.close()

        where:
        name  | channel  | serverConfig                                                                                                           | clientConfig
        'h2c' | 'Socket' | ['micronaut.server.http-version': '2.0', 'micronaut.server.ssl.enabled': false]                                        | ['micronaut.http.client.plaintext-mode': 'H2C']
        'h2'  | 'Socket' | ['micronaut.server.http-version': '2.0', 'micronaut.server.ssl.enabled': true, 'micronaut.server.ssl.port': -1,
                             'micronaut.server.ssl.buildSelfSigned': true]                                                                          | ['micronaut.http.client.alpn-modes': ['h2']]
        'h3'  | 'Quic'   | ['micronaut.server.ssl.enabled': true, 'micronaut.server.ssl.buildSelfSigned': true,
                             'micronaut.server.netty.listeners.a.family': 'QUIC', 'micronaut.server.netty.listeners.a.port': -1]                    | ['micronaut.http.client.alpn-modes': ['h3']]
    }

    @Requires(property = 'spec.name', value = 'ClientSetupDeadlineSpec')
    @Controller("/setup-deadline")
    static class Ctrl {
        @Get
        String get(HttpRequest<?> request) {
            // one stream channel per request, the parent is the connection
            def connection = ((NettyHttpRequest<?>) request).channelHandlerContext.channel().parent()
            return connection.class.simpleName + " " + connection.id()
        }
    }
}
