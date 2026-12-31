package io.micronaut.http.client.filter

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.type.Argument
import io.micronaut.core.type.Headers
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Consumes
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.body.BodyElements
import io.micronaut.http.body.TypedMessageBodyReader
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
import jakarta.inject.Singleton
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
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

    void "the only connection is released: #fix"(String fix, boolean fails, List<String> expected) {
        given:
        def ctx = ApplicationContext.run([
                'spec.name'                                                 : SPEC,
                'micronaut.http.client.pool.max-concurrent-http1-connections': 1,
                'micronaut.http.client.pool.acquire-timeout'                : '3s',
                'micronaut.http.client.read-timeout'                        : '10s'
        ])
        StreamingHttpClient single = ctx.createBean(StreamingHttpClient, server.URL)
        def request = HttpRequest.GET("/mutable-filter/large-stream?fix=$fix")

        when:
        def error = null
        def names = null
        try {
            names = Flux.from(single.jsonStream(request, Item)).collectList().block()*.name
        } catch (Exception e) {
            error = e
        }

        then:
        (error != null) == fails
        fails || names == expected

        and:
        single.toBlocking().retrieve('/mutable-filter/json?fix=argument', Item).name == 'a'

        when:
        def elements = null
        def asyncError = null
        try {
            elements = single.toAsyncStreaming().jsonStream(request, Argument.of(Item)).toCompletableFuture().get()
        } catch (Exception e) {
            asyncError = e
        }
        def element = elements?.next()?.toCompletableFuture()?.get()
        elements?.close()

        then:
        (asyncError != null) == fails
        fails || element.get().name == expected[0]
        single.toBlocking().retrieve('/mutable-filter/json?fix=argument', Item).name == 'a'

        when: 'the elements are read to the end, and not closed'
        def drained = fails ? null : single.toAsyncStreaming().jsonStream(request, Argument.of(Item)).toCompletableFuture().get()
        drained?.next()?.toCompletableFuture()?.get()
        def end = drained?.next()?.toCompletableFuture()?.get()

        then:
        fails || end.isEmpty()
        fails || drained.state() == BodyElements.State.COMPLETED
        single.toBlocking().retrieve('/mutable-filter/json?fix=argument', Item).name == 'a'
        fails || drained.next().toCompletableFuture().get().isEmpty()

        when: 'the elements are consumed, and not closed'
        def consumed = []
        if (!fails) {
            single.toAsyncStreaming().jsonStream(request, Argument.of(Item)).toCompletableFuture().get().forEach {
                consumed << it.name
                CompletableFuture.completedStage(null)
            }.toCompletableFuture().get()
        }

        then:
        fails || consumed == expected
        single.toBlocking().retrieve('/mutable-filter/json?fix=argument', Item).name == 'a'

        cleanup:
        single.close()
        ctx.close()

        where:
        fix              | fails | expected
        'none'           | true  | null
        'replace-stream' | false | ['replaced']
        'wrap-stream'    | false | ['a']
    }

    void "a filter corrects the headers and reads the first element itself"() {
        given:
        SseClient sse = server.applicationContext.createBean(SseClient, server.URL)

        when:
        def response = sse.toAsyncStreaming().exchangeEventStream(HttpRequest.GET('/mutable-filter/broken-events?fix=events-read'), Argument.of(Item), HttpClient.DEFAULT_ERROR_TYPE).toCompletableFuture().get()

        then:
        response.header('x-first') == 'a'
        response.header('x-added') == 'events-read'
        response.body().next().toCompletableFuture().get().get().data.name == 'b'

        cleanup:
        response?.body()?.close()
        sse.close()
    }

    void "a filter that reads elements without a reader gets a failed stage"() {
        given:
        ResponseFilters filters = server.applicationContext.getBean(ResponseFilters)

        when:
        streaming.toAsyncStreaming().jsonStream(HttpRequest.GET('/mutable-filter/broken-stream?fix=read-fails'), Argument.of(Item)).toCompletableFuture().get()

        then:
        thrown(Exception)
        filters.failedStage
        filters.state == BodyElements.State.FAILED
        filters.failure != null
        filters.closedRead instanceof IllegalStateException
    }

    void "a reader sees the other headers a filter changed, also after the body was read as another type"() {
        expect:
        client.toBlocking().retrieve("/mutable-filter/custom?fix=$fix", Custom).suffix == 'changed'

        where:
        fix << ['suffix', 'read-then-suffix']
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

    static class Custom {
        String suffix
    }

    @Requires(property = 'spec.name', value = SPEC)
    @Singleton
    @Consumes('application/x-custom')
    static class CustomReader implements TypedMessageBodyReader<Custom> {
        Argument<Custom> getType() { Argument.of(Custom) }

        Custom read(Argument<Custom> type, MediaType mediaType, Headers httpHeaders, InputStream inputStream) {
            new Custom(suffix: httpHeaders.get('x-suffix'))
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

        @Get(value = '/large-stream', produces = 'application/x-broken')
        String largeStream() { '{"name":"a"}\n' * 200_000 }

        @Get(value = '/custom', produces = 'application/x-custom')
        HttpResponse<String> custom() { HttpResponse.ok('body').header('x-suffix', 'received') }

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

        boolean failedStage
        BodyElements.State state
        Throwable failure
        Throwable closedRead

        @ResponseFilter
        void argument(HttpRequest<?> request, MutableHttpResponse<?> response) {
            switch (request.parameters.get('fix')) {
                case 'argument': fix('argument', response); break
                case 'stream': fix('stream', response, MediaType.APPLICATION_JSON_STREAM); break
                case 'events': fix('events', response, MediaType.TEXT_EVENT_STREAM); break
                case 'suffix': response.headers.set('x-suffix', 'changed'); break
                case 'read-then-suffix':
                    assert response.getBody(String).get() == 'body'
                    response.headers.set('x-suffix', 'changed')
                    break
                case 'replace-stream':
                    if (response.body() instanceof BodyElements) {
                        def items = [new Item(name: 'replaced')].iterator()
                        response.body(BodyElements.of { CompletableFuture.completedStage(items.hasNext() ? Optional.of(items.next()) : Optional.empty()) })
                    } else {
                        response.body(Flux.just(new Item(name: 'replaced')))
                    }
                    break
                case 'wrap-stream':
                    // only the first element of the received ones
                    fix('wrap-stream', response, MediaType.APPLICATION_JSON_STREAM)
                    def received = response.body()
                    if (received instanceof BodyElements) {
                        boolean read = false
                        response.body(BodyElements.of {
                            if (read) {
                                return CompletableFuture.completedStage(Optional.empty())
                            }
                            read = true
                            received.next()
                        })
                    } else {
                        response.body(Flux.from(received).take(1))
                    }
                    break
                case 'read-fails':
                    failedStage = response.body().next().toCompletableFuture().isCompletedExceptionally()
                    state = response.body().state()
                    failure = response.body().failure()
                    response.body().close()
                    try {
                        response.body().next()
                    } catch (IllegalStateException e) {
                        closedRead = e
                    }
                    break
                case 'replace': response.status(202).body(new Item(name: 'replaced')); break
                case 'read-then-fix':
                    assert response.body() == null
                    fix('read-then-fix', response)
            }
        }

        @ResponseFilter
        CompletionStage<MutableHttpResponse<?>> readsFirst(HttpRequest<?> request, MutableHttpResponse<?> response) {
            if (request.parameters.get('fix') != 'events-read') {
                return CompletableFuture.completedStage(response)
            }
            fix('events', response, MediaType.TEXT_EVENT_STREAM)
            response.body().next().thenApply { first ->
                response.header('x-first', first.get().data.name)
                response.headers.set('x-added', 'events-read')
                response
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
