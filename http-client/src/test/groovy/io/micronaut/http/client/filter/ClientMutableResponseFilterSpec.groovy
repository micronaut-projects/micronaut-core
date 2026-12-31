package io.micronaut.http.client.filter

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.RawHttpClient
import io.micronaut.http.client.StreamingHttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.sse.SseClient
import io.micronaut.http.cookie.Cookie
import io.micronaut.http.filter.FilterContinuation
import io.micronaut.http.sse.Event
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletionStage

/**
 * Client filters can change the response in place, and the body is decoded once they ran.
 */
@Issue("https://github.com/micronaut-projects/micronaut-core/issues/10008")
class ClientMutableResponseFilterSpec extends Specification {

    static final String SPEC = 'ClientMutableResponseFilterSpec'

    @Shared @AutoCleanup EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': SPEC])
    @Shared @AutoCleanup HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
    @Shared @AutoCleanup StreamingHttpClient streaming = server.applicationContext.createBean(StreamingHttpClient, server.URL)

    void "a filter changes the headers of the response: #path"(String path) {
        when:
        def response = client.toBlocking().exchange("/mutable-filter/json?fix=$path", Item)

        then:
        response.header('x-added') == path
        response.header('x-received') == 'yes'
        response.getCookie('c').get().value == 'v'
        response.body() == new Item(name: 'a')
        response.getBody(String).get() == '{"name":"a"}'

        where:
        path << ['argument', 'request-and-argument', 'blocking', 'reactive', 'stage', 'manual']
    }

    void "the body is decoded per the content type the filter set: #path"(String path) {
        expect:
        client.toBlocking().retrieve("/mutable-filter/broken?fix=$path", Item) == new Item(name: 'a')
        client.toBlocking().retrieve("/mutable-filter/invalid?fix=$path", Item) == new Item(name: 'a')
        client.toBlocking().exchange("/mutable-filter/broken?fix=$path", Item).contentType.get() == MediaType.APPLICATION_JSON_TYPE

        where:
        path << ['argument', 'blocking', 'reactive', 'stage', 'manual']
    }

    void "a declarative client gets the corrected body"() {
        expect:
        server.applicationContext.getBean(ItemClient).broken('argument') == new Item(name: 'a')
    }

    void "the content type can be corrected after the body was read"() {
        expect:
        client.toBlocking().retrieve('/mutable-filter/broken?fix=read-then-fix', Item) == new Item(name: 'a')
    }

    void "a filter replaces the status and the body"() {
        when:
        def response = client.toBlocking().exchange('/mutable-filter/json?fix=replace', Item)

        then:
        response.code() == 202
        response.body() == new Item(name: 'replaced')
    }

    void "a failure to decode the body is reported as before, also when a filter reads the body: #path"(String path) {
        when:
        client.toBlocking().exchange("/mutable-filter/malformed?fix=$path", Item)

        then:
        def e = thrown(HttpClientResponseException)
        e.message.startsWith('Error decoding HTTP response body')
        e.response.getBody(String).get() == 'not json'

        where:
        path << ['none', 'argument', 'read']
    }

    void "an error status still fails the exchange"() {
        when:
        client.toBlocking().exchange('/mutable-filter/missing?fix=argument', Item)

        then:
        def e = thrown(HttpClientResponseException)
        e.code() == 404
        e.response.header('x-added') == null
    }

    void "the elements of a JSON stream are decoded per the content type the filter set"() {
        expect:
        Flux.from(streaming.jsonStream(HttpRequest.GET('/mutable-filter/broken-stream?fix=stream'), Item)).collectList().block()*.name == ['a', 'b']
        def elements = streaming.toAsyncStreaming().jsonStream(HttpRequest.GET('/mutable-filter/broken-stream?fix=stream'), Argument.of(Item)).toCompletableFuture().get()
        elements.next().toCompletableFuture().get().get().name == 'a'
        elements.next().toCompletableFuture().get().get().name == 'b'
        elements.next().toCompletableFuture().get().isEmpty()
        elements.close()
    }

    void "a JSON stream that no filter corrects fails"() {
        when:
        Flux.from(streaming.jsonStream(HttpRequest.GET('/mutable-filter/broken-stream?fix=argument-only-header'), Item)).collectList().block()

        then:
        thrown(Exception)

        and: 'the connection is not leaked'
        client.toBlocking().retrieve('/mutable-filter/json?fix=argument', Item).name == 'a'
    }

    void "events are decoded per the content type the filter set"() {
        given:
        SseClient sse = server.applicationContext.createBean(SseClient, server.URL)

        when:
        List<HttpResponse<Event<Item>>> events = Flux.from(sse.exchangeEventStream(HttpRequest.GET('/mutable-filter/broken-events?fix=events'), Argument.of(Item), HttpClient.DEFAULT_ERROR_TYPE)).collectList().block()

        then:
        events*.body()*.data*.name == ['a', 'b']
        events[0].header('x-added') == 'events'

        cleanup:
        sse.close()
    }

    void "the pieces of a streamed response keep the changed headers"() {
        when:
        def pieces = Flux.from(streaming.exchangeStream(HttpRequest.GET('/mutable-filter/json?fix=argument'))).map {
            [it.header('x-added'), new String(it.body().toByteArray())]
        }.collectList().block()

        then:
        pieces*.get(0).unique() == ['argument']
        pieces*.get(1).join('') == '{"name":"a"}'
    }

    void "a raw response keeps its bytes"() {
        given:
        RawHttpClient raw = server.applicationContext.createBean(RawHttpClient, server.URL)

        when:
        def response = Mono.from(raw.exchange(HttpRequest.GET("$server.URL/mutable-filter/json?fix=argument"), null, null)).block()

        then:
        response.header('x-added') == 'argument'
        new String(response.byteBody().buffer().get().toByteArray()) == '{"name":"a"}'

        cleanup:
        response?.close()
        raw.close()
    }

    @Introspected
    static class Item {
        String name

        boolean equals(Object o) {
            o instanceof Item && o.name == name
        }

        int hashCode() {
            name.hashCode()
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @Client('/mutable-filter')
    static interface ItemClient {
        @Get('/broken{?fix}')
        @Header(name = 'Accept', value = '*/*')
        Item broken(String fix)
    }

    @Requires(property = 'spec.name', value = SPEC)
    @Controller('/mutable-filter')
    static class ItemController {
        @Get('/json')
        HttpResponse<String> json() {
            HttpResponse.ok('{"name":"a"}').contentType(MediaType.APPLICATION_JSON_TYPE).header('x-received', 'yes').cookie(Cookie.of('c', 'v'))
        }

        @Get(value = '/broken', produces = 'application/x-broken')
        String broken() { '{"name":"a"}' }

        @Get(value = '/invalid', produces = 'application/json-seq')
        String invalid() { '{"name":"a"}' }

        @Get(value = '/malformed', produces = 'application/json')
        String malformed() { 'not json' }

        @Get('/missing')
        HttpResponse<?> missing() { HttpResponse.notFound() }

        @Get(value = '/broken-stream', produces = 'application/x-broken')
        String brokenStream() { '{"name":"a"}\n{"name":"b"}' }

        @Get(value = '/broken-events', produces = MediaType.ALL)
        HttpResponse<String> brokenEvents() {
            HttpResponse.ok('data: {"name":"a"}\n\ndata: {"name":"b"}\n\n').contentType('application/x-broken')
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @ClientFilter('/mutable-filter/**')
    static class ResponseFilters {

        private static void fix(String fix, MutableHttpResponse<?> response, String type = MediaType.APPLICATION_JSON) {
            response.header('x-added', fix)
            response.headers.set(HttpHeaders.CONTENT_TYPE, type)
        }

        @ResponseFilter
        void argument(HttpRequest<?> request, MutableHttpResponse<?> response) {
            switch (request.parameters.get('fix')) {
                case 'argument': fix('argument', response); break
                case 'stream': fix('stream', response, MediaType.APPLICATION_JSON_STREAM); break
                case 'events': fix('events', response, MediaType.TEXT_EVENT_STREAM); break
                case 'replace': response.status(202).body(new Item(name: 'replaced')); break
                case 'read-then-fix':
                    assert response.body() == null
                    fix('read-then-fix', response)
            }
        }

        @ResponseFilter
        Publisher<MutableHttpResponse<?>> returned(io.micronaut.http.MutableHttpRequest<?> request, MutableHttpResponse<?> response) {
            if (request.parameters.get('fix') == 'request-and-argument') {
                fix('request-and-argument', response)
            }
            Mono.just(response)
        }

        @ResponseFilter
        HttpResponse<?> manual(HttpRequest<?> request, HttpResponse<?> response) {
            if (request.parameters.get('fix') == 'read') {
                response.body()
            }
            if (request.parameters.get('fix') != 'manual') {
                return response
            }
            def mutable = response.toMutableResponse()
            fix('manual', mutable)
            mutable
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @ClientFilter('/mutable-filter/**')
    static class ContinuationFilters {

        @RequestFilter
        @ExecuteOn(TaskExecutors.BLOCKING)
        void blocking(HttpRequest<?> request, FilterContinuation<MutableHttpResponse<?>> continuation) {
            MutableHttpResponse<?> response = continuation.proceed()
            if (request.parameters.get('fix') == 'blocking') {
                ResponseFilters.fix('blocking', response)
            }
        }

        @RequestFilter
        Publisher<MutableHttpResponse<?>> reactive(HttpRequest<?> request, FilterContinuation<Publisher<MutableHttpResponse<?>>> continuation) {
            Mono.from(continuation.proceed()).doOnNext {
                if (request.parameters.get('fix') == 'reactive') {
                    ResponseFilters.fix('reactive', it)
                }
            }
        }

        @RequestFilter
        CompletionStage<MutableHttpResponse<?>> stage(HttpRequest<?> request, FilterContinuation<CompletionStage<MutableHttpResponse<?>>> continuation) {
            continuation.proceed().thenApply {
                if (request.parameters.get('fix') == 'stage') {
                    ResponseFilters.fix('stage', it)
                }
                it
            }
        }
    }
}
