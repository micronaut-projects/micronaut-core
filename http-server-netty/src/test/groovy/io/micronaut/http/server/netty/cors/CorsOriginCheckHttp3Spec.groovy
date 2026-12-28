package io.micronaut.http.server.netty.cors

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * A request over HTTP/3 is over https: QUIC always encrypts, so the origin check refuses a page on http.
 */
class CorsOriginCheckHttp3Spec extends Specification {

    @AutoCleanup
    ApplicationContext ctx

    @AutoCleanup
    HttpClient client

    EmbeddedServer server

    def setup() {
        ctx = ApplicationContext.run([
                'spec.name': 'CorsOriginCheckHttp3Spec',
                'micronaut.server.cors.origin-check': 'all',
                'micronaut.server.ssl.enabled': true,
                'micronaut.server.ssl.buildSelfSigned': true,
                'micronaut.server.netty.listeners.a.family': 'QUIC',
                'micronaut.server.netty.listeners.a.port': -1,
                'micronaut.http.client.alpn-modes': ['h3'],
                'micronaut.http.client.ssl.insecure-trust-all-certificates': true,
        ])
        server = ctx.getBean(EmbeddedServer)
        server.start()
        client = ctx.createBean(HttpClient, server.URI)
    }

    def cleanup() {
        server?.close()
    }

    void "a request over HTTP/3 is secure"() {
        expect:
        client.toBlocking().retrieve('/check-h3/secure') == 'true'
    }

    void "a page on http is not the origin of a request over HTTP/3"() {
        expect:
        status("https://${server.host}:${server.port}") == 200
        status("http://${server.host}:${server.port}") == 403
    }

    private int status(String origin) {
        try {
            return client.toBlocking().exchange(HttpRequest.POST('/check-h3', 'x')
                .contentType(MediaType.TEXT_PLAIN_TYPE).header('Origin', origin)).status().code
        } catch (HttpClientResponseException e) {
            return e.status.code
        }
    }

    @Requires(property = 'spec.name', value = 'CorsOriginCheckHttp3Spec')
    @Controller('/check-h3')
    static class Ctrl {
        @Get('/secure')
        String secure(HttpRequest<?> request) {
            return String.valueOf(request.isSecure())
        }

        @Post
        @Consumes(MediaType.TEXT_PLAIN)
        String post(@Body String body) {
            return 'ok'
        }
    }
}
