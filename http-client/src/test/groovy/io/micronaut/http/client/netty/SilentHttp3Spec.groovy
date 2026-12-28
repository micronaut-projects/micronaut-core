package io.micronaut.http.client.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.HttpClient
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

@Timeout(60)
class SilentHttp3Spec extends Specification {
    def "an HTTP/3 connection whose server never answers fails after the read timeout"() {
        given:
        def udp = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        def ctx = ApplicationContext.run([
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
                'micronaut.http.client.alpn-modes'                         : ['h3'],
                'micronaut.http.client.read-timeout'                       : '1s',
                'micronaut.http.client.request-timeout'                    : '30s',
        ])
        def client = ctx.createBean(HttpClient, URI.create("https://127.0.0.1:" + udp.localPort))

        when:
        Mono.from(client.exchange("/")).toFuture().get(20, TimeUnit.SECONDS)

        then:
        def e = thrown(ExecutionException)
        e.cause.message.contains("Connection setup did not complete")

        cleanup:
        client.close()
        ctx.close()
        udp.close()
    }
}
