package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.convert.ConversionService
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/14782")
class JdkHttpClientCloseSpec extends Specification {

    @Shared @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
        'spec.name': 'JdkHttpClientCloseSpec'
    ])

    def "close closes the underlying JDK client"() {
        given:
        def client = new DefaultJdkHttpClient(server.URI, ConversionService.SHARED)

        expect:
        client.running
        client.toBlocking().retrieve('/close/ping') == 'pong'

        when:
        client.close()

        then:
        !client.running

        when:
        client.toBlocking().retrieve('/close/ping')

        then:
        thrown(HttpClientException)

        cleanup:
        client.close()
    }

    def "closing the blocking client closes the client it was made from"() {
        given:
        def client = new DefaultJdkHttpClient(server.URI, ConversionService.SHARED)
        def blocking = client.toBlocking()

        expect:
        blocking.retrieve('/close/ping') == 'pong'

        when:
        blocking.close()

        then:
        !blocking.running
        !client.running

        when:
        blocking.retrieve('/close/ping')

        then:
        thrown(HttpClientException)
    }

    @Requires(property = 'spec.name', value = 'JdkHttpClientCloseSpec')
    @Controller('/close')
    static class CloseController {
        @Get('/ping')
        String ping() { 'pong' }
    }
}
