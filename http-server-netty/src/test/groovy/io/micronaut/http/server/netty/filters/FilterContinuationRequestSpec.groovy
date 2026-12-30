package io.micronaut.http.server.netty.filters

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Order
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpRequestWrapper
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.ServerHttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.filter.FilterContinuation
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class FilterContinuationRequestSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'FilterContinuationRequestSpec'])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "a response filter sees the request that a #kind filter proceeded with"() {
        when:
        def response = client.toBlocking().exchange("/continuation-request/$kind", String)

        then:
        response.body() == 'route'
        response.header('X-Request') == 'ReplacedRequest'
        response.header('X-Server-Request') == "/continuation-request/$kind"

        where:
        kind << ['blocking', 'future']
    }

    void "a response filter is given the server request after a filter replaced it with one that is not"() {
        when:
        def response = client.toBlocking().exchange('/continuation-request/own', String)

        then:
        response.body() == 'own'
        response.header('X-Path') == '/replacement'
        response.header('X-Server-Request') == '/continuation-request/own'
    }

    @Requires(property = 'spec.name', value = 'FilterContinuationRequestSpec')
    @Controller('/continuation-request')
    static class Route {
        @Get(value = '/{kind}', produces = 'text/plain')
        String get(String kind) {
            'route'
        }
    }

    static class ReplacedRequest<B> extends HttpRequestWrapper<B> {
        ReplacedRequest(HttpRequest<B> delegate) {
            super(delegate)
        }
    }

    @Requires(property = 'spec.name', value = 'FilterContinuationRequestSpec')
    @ServerFilter('/continuation-request/blocking')
    static class BlockingFilter {
        @RequestFilter
        @ExecuteOn(TaskExecutors.BLOCKING)
        HttpResponse<?> filter(HttpRequest<?> request, FilterContinuation<HttpResponse<?>> continuation) {
            continuation.request(new ReplacedRequest<>(request)).proceed()
        }
    }

    @Requires(property = 'spec.name', value = 'FilterContinuationRequestSpec')
    @ServerFilter('/continuation-request/own')
    static class OwnResponseFilter {
        @RequestFilter
        @ExecuteOn(TaskExecutors.BLOCKING)
        HttpResponse<?> filter(FilterContinuation<HttpResponse<?>> continuation) {
            continuation.request(HttpRequest.GET('/replacement'))
            HttpResponse.ok('own')
        }
    }

    @Requires(property = 'spec.name', value = 'FilterContinuationRequestSpec')
    @ServerFilter('/continuation-request/future')
    static class FutureFilter {
        @RequestFilter
        CompletableFuture<MutableHttpResponse<?>> filter(HttpRequest<?> request, FilterContinuation<Publisher<MutableHttpResponse<?>>> continuation) {
            Mono.from(continuation.request(new ReplacedRequest<>(request)).proceed()).toFuture()
        }
    }

    @Requires(property = 'spec.name', value = 'FilterContinuationRequestSpec')
    @ServerFilter('/continuation-request/**')
    @Order(-100)
    static class Observer {
        @ResponseFilter
        void observe(HttpRequest<?> request, MutableHttpResponse<?> response) {
            response.header('X-Request', request.class.simpleName)
            response.header('X-Path', request.path)
        }

        @ResponseFilter
        void observeServer(ServerHttpRequest<?> request, MutableHttpResponse<?> response) {
            response.header('X-Server-Request', request.path)
        }
    }
}
