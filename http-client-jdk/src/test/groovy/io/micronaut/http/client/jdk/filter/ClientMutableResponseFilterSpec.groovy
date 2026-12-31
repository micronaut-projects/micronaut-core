package io.micronaut.http.client.jdk.filter

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.filter.FilterContinuation
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/10008")
class ClientMutableResponseFilterSpec extends Specification {

    static final String SPEC = 'JdkClientMutableResponseFilterSpec'

    @Shared @AutoCleanup EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': SPEC])
    @Shared @AutoCleanup HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
    @Shared @AutoCleanup StreamingHttpClient streaming = server.applicationContext.createBean(StreamingHttpClient, server.URL)

    void "the body is decoded per the content type the filter set: #path"(String path) {
        when:
        def response = client.toBlocking().exchange("/jdk-mutable-filter/$path", Map)

        then:
        response.body() == [name: 'a']
        response.contentType.get() == MediaType.APPLICATION_JSON_TYPE
        response.header('x-added') == 'yes'

        where:
        path << ['argument', 'continuation']
    }

    void "the elements of a JSON stream are decoded per the content type the filter set"() {
        expect:
        Flux.from(streaming.jsonStream(HttpRequest.GET('/jdk-mutable-filter/stream'), Map)).collectList().block() == [[name: 'a'], [name: 'b']]
    }

    @Requires(property = 'spec.name', value = SPEC)
    @Controller('/jdk-mutable-filter')
    static class BrokenController {
        @Get(value = '/argument', produces = 'application/x-broken')
        String argument() { '{"name":"a"}' }

        @Get(value = '/continuation', produces = 'application/x-broken')
        String continuation() { '{"name":"a"}' }

        @Get(value = '/stream', produces = 'application/x-broken')
        String stream() { '{"name":"a"}\n{"name":"b"}' }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @ClientFilter
    static class FixingFilter {
        @ResponseFilter('/jdk-mutable-filter/argument')
        void argument(MutableHttpResponse<?> response) {
            response.header('x-added', 'yes').contentType(MediaType.APPLICATION_JSON_TYPE)
        }

        @ResponseFilter('/jdk-mutable-filter/stream')
        void stream(MutableHttpResponse<?> response) {
            response.contentType(MediaType.APPLICATION_JSON_STREAM_TYPE)
        }

        @RequestFilter('/jdk-mutable-filter/continuation')
        @ExecuteOn(TaskExecutors.BLOCKING)
        void continuation(FilterContinuation<MutableHttpResponse<?>> continuation) {
            continuation.proceed().header('x-added', 'yes').contentType(MediaType.APPLICATION_JSON_TYPE)
        }
    }
}
