package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.buffer.ByteArrayBufferFactory
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.body.ByteBodyFactory
import io.micronaut.runtime.server.EmbeddedServer
import org.jspecify.annotations.Nullable
import reactor.core.publisher.Mono
import spock.lang.Issue
import spock.lang.Specification

import java.nio.charset.StandardCharsets

class RawHttpClientRedirectBodySpec extends Specification {
    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/14818")
    def 'raw POST preserves its body after a 307 redirect'() {
        given:
        def server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'RawHttpClientRedirectBodySpec'])
        def client = server.applicationContext.createBean(RawHttpClient, server.URI)
        def request = HttpRequest.POST('/raw-redirect/start', null).contentType(MediaType.TEXT_PLAIN_TYPE)
        def requestBody = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE)
                .adapt('hello'.getBytes(StandardCharsets.UTF_8))

        when:
        def response = Mono.from(client.exchange(request, requestBody, null)).block()
        def responseBody = response.byteBody().buffer().get()

        then:
        response.status() == HttpStatus.OK
        responseBody.toString(StandardCharsets.UTF_8) == 'received:hello'

        cleanup:
        responseBody?.close()
        response?.close()
        client?.close()
        server?.close()
    }

    @Requires(property = 'spec.name', value = 'RawHttpClientRedirectBodySpec')
    @Controller('/raw-redirect')
    static class RedirectController {
        @Post('/start')
        HttpResponse<?> redirect(@Body String body) {
            return HttpResponse.temporaryRedirect(URI.create('/raw-redirect/target'))
        }

        @Post('/target')
        String target(@Body @Nullable String body) {
            return 'received:' + (body ?: '')
        }
    }
}
