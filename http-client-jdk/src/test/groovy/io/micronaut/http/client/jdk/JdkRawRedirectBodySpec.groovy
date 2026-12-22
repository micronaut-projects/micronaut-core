package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.http.ByteBodyHttpResponse
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.body.ByteBodyFactory
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.RawHttpClient
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.concurrent.TimeUnit

class JdkRawRedirectBodySpec extends Specification {
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'JdkRawRedirectBodySpec'])

    @AutoCleanup
    RawHttpClient client = new JdkHttpClientFactory().createRawClient(server.URI, new DefaultHttpClientConfiguration())

    // https://github.com/micronaut-projects/micronaut-core/issues/14810
    void 'a raw POST replays its buffered body after a 307 redirect'() {
        given:
        String payload = 'redirected payload'
        def body = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)
            .adapt(payload.getBytes(StandardCharsets.UTF_8))
        def request = HttpRequest.POST('/jdk-raw-redirect/start', null).contentType(MediaType.TEXT_PLAIN_TYPE)

        when:
        def response = Mono.from(client.exchange(request, body, null))
            .cast(ByteBodyHttpResponse).block(Duration.ofSeconds(10))

        then:
        response.status == HttpStatus.OK
        response.byteBody().buffer().get(10, TimeUnit.SECONDS).toString(StandardCharsets.UTF_8) == payload

        cleanup:
        response?.close()
    }

    @Requires(property = 'spec.name', value = 'JdkRawRedirectBodySpec')
    @Controller('/jdk-raw-redirect')
    static class RedirectController {
        @Post(value = '/start', consumes = MediaType.TEXT_PLAIN)
        HttpResponse<?> redirect(@Body String body) {
            HttpResponse.status(HttpStatus.TEMPORARY_REDIRECT).headers { it.location(URI.create('/jdk-raw-redirect/target')) }
        }

        @Post(value = '/target', consumes = MediaType.TEXT_PLAIN, produces = MediaType.TEXT_PLAIN)
        String echo(@Body String body) {
            body
        }
    }
}
