package io.micronaut.docs.http.client.proxy

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Produces
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration

/**
 * The guide example of a filter that discards an upstream response it does not relay: it frees
 * the single pooled upstream connection, also for a status code {@link HttpStatus} does not know.
 */
class DiscardingProxyFilterSpec extends Specification {

    static final int CHUNKS = 64
    static final int CHUNK_SIZE = 64 * 1024

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
        'spec.name'                                               : 'DiscardingProxyFilterSpec',
        'micronaut.http.client.pool.enabled'                      : true,
        // one connection: an upstream response that is not discarded keeps it busy
        'micronaut.http.client.pool.max-concurrent-http1-connections': 1,
        'micronaut.http.client.pool.acquire-timeout'              : '3s',
        'micronaut.http.client.read-timeout'                      : '30s',
    ])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URI)

    void "a 2xx upstream response is relayed"() {
        expect:
        client.toBlocking().retrieve('/gateway/ok') == 'ok'
    }

    void "an upstream #code response is discarded and answered with 502"() {
        when:
        client.toBlocking().exchange("/gateway/status/$code")

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_GATEWAY

        and: 'the discarded response freed the single pooled upstream connection'
        client.toBlocking().retrieve('/gateway/ok') == 'ok'

        where:
        code << [500, 520]
    }

    @Requires(property = 'spec.name', value = 'DiscardingProxyFilterSpec')
    @Controller('/upstream')
    static class UpstreamController {
        @Get('/ok')
        String ok() {
            return 'ok'
        }

        @Get('/status/{code}')
        @Produces(MediaType.APPLICATION_OCTET_STREAM)
        HttpResponse<Flux<byte[]>> status(int code) {
            byte[] chunk = new byte[CHUNK_SIZE]
            return HttpResponse.ok(Flux.range(0, CHUNKS).map { chunk }.delayElements(Duration.ofMillis(5))).status(code, 'Upstream Error')
        }
    }
}
