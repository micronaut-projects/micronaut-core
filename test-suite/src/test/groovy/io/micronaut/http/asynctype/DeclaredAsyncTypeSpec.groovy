package io.micronaut.http.asynctype

import io.micronaut.aop.Around
import io.micronaut.aop.InterceptedMethod
import io.micronaut.aop.InterceptorBean
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Order
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.execution.CompletionStages
import io.micronaut.core.type.Argument
import io.micronaut.function.FunctionBean
import io.micronaut.function.client.FunctionClient
import io.micronaut.function.client.FunctionDefinition
import io.micronaut.function.client.http.HttpFunctionExecutor
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpRequestWrapper
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Error
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.filter.FilterContinuation
import io.micronaut.retry.annotation.Fallback
import io.micronaut.retry.annotation.Recoverable
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.WebSocketSession
import io.micronaut.websocket.annotation.ClientWebSocket
import io.micronaut.websocket.annotation.OnError
import io.micronaut.websocket.annotation.OnMessage
import io.micronaut.websocket.annotation.OnOpen
import io.micronaut.websocket.annotation.ServerWebSocket
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Function

/**
 * A type that a module declares to be asynchronous, wherever Core waits for a CompletionStage.
 */
class DeclaredAsyncTypeSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'DeclaredAsyncTypeSpec'])

    @Shared
    @AutoCleanup
    HttpClient httpClient = server.applicationContext.createBean(HttpClient, server.URL)

    BlockingHttpClient getHttp() {
        httpClient.toBlocking()
    }

    void "the type is asynchronous and not reactive"() {
        given:
        def argument = Argument.of(Deferred, String)

        expect:
        argument.async
        argument.asyncOrReactive
        !argument.reactive
        !argument.isVoid()
        Argument.of(Deferred, Void).isVoid()

        and: 'other types are what they were'
        Argument.of(CompletableFuture, String).async
        Argument.of(CompletionStage, String).async
        !Argument.of(List, String).async
        !Argument.STRING.async
        Argument.of(Deferred.AndReactive, String).async
        Argument.of(Deferred.AndReactive, String).reactive
        Argument.of(Deferred.of(new CompletableFuture<String>()).getClass(), String).async
    }

    void "advice waits for the value and returns the declared type"() {
        given:
        def service = server.applicationContext.getBean(DeferredService)
        def advice = server.applicationContext.getBean(ObservedInterceptor)
        advice.events.clear()

        when:
        Deferred<String> result = service.greet('Fred')

        then: 'it is not taken for the result'
        advice.resultType == InterceptedMethod.ResultType.COMPLETION_STAGE
        result.join() == 'Hello Fred'
        advice.events.poll(5, TimeUnit.SECONDS) == 'Hello Fred'

        when:
        service.fail().join()

        then:
        def e = thrown(CompletionException)
        e.cause.message == 'too late'
        advice.events.poll(5, TimeUnit.SECONDS) == 'failed: too late'
    }

    void "a fallback completes the value of a method that fails"() {
        given:
        def service = server.applicationContext.getBean(RecoverableService)

        expect:
        service.recovered().join() == 'fallback'

        when:
        service.failed().join()

        then:
        def e = thrown(CompletionException)
        e.cause.message == 'fallback'
    }

    void "the exception of advice is in the returned value"() {
        when:
        Deferred<String> result = server.applicationContext.getBean(DeferredService).greet('')

        then:
        noExceptionThrown()

        when:
        result.join()

        then:
        def e = thrown(CompletionException)
        e.cause instanceof IllegalArgumentException
    }

    void "a route answers #path with the value"() {
        expect:
        http.retrieve("/deferred/$path") == body

        where:
        path             | body
        'text'           | 'text'
        'nested'         | 'nested'
        'ready'          | 'ready'
        'body'           | 'body'
        'mono'           | 'mono'
        'json'           | '{"name":"json"}'
        'both-body'      | '{"name":"both"}'
        'reactive-body'  | '{"name":"reactive"}'
        'stage-body'     | '{"name":"stage"}'
        'reactive-stage' | '{"name":"reactive stage"}'
        'hybrid-body'    | '{"name":"hybrid"}'
        'hybrid-nested'  | '{"name":"hybrid nested"}'
        'hybrid-mono'    | '{"name":"hybrid mono"}'
        'hybrid-stage'   | '{"name":"hybrid stage"}'
        'hybrid-stages'  | '{"name":"hybrid stages"}'
        'hybrid-in-mono' | '{"name":"hybrid in mono"}'
        'hybrid-flow'    | '{"name":"hybrid flow"}'
        'both'           | 'both by request by response'
        'both-around'    | 'both-around by continuation'
        'filtered'       | 'filtered by request by response'
        'around'         | 'around by continuation'
    }

    void "a response filter sees the request that the filter of #path proceeded with"() {
        when:
        def response = http.exchange("/deferred/$path", String)

        then:
        response.body() == path
        response.header('X-Request') == 'replaced'

        where:
        path << ['replaced', 'replaced-both']
    }

    void "a route that declares no value answers without a body"() {
        when:
        def response = http.exchange('/deferred/void', String)

        then:
        response.status == HttpStatus.OK
        !response.body()
    }

    void "a route without a value or with an error answers #path with #status"() {
        when:
        http.retrieve("/deferred/$path")

        then:
        def e = thrown(HttpClientResponseException)
        e.status == status

        where:
        path          | status
        'null'        | HttpStatus.NOT_FOUND
        'null-body'   | HttpStatus.NOT_FOUND
        'failed'      | HttpStatus.CONFLICT
        'failed-body' | HttpStatus.CONFLICT
    }

    void "a declarative client returns the type"() {
        given:
        def client = server.applicationContext.getBean(DeferredClient)

        expect:
        client.text().join() == 'text'
        client.response().join().body() == 'text'

        when:
        client.failed().join()

        then:
        def e = thrown(CompletionException)
        ((HttpClientResponseException) e.cause).status == HttpStatus.CONFLICT
    }

    void "a function client returns the type"() {
        given:
        def context = server.applicationContext
        def definition = Stub(FunctionDefinition) {
            getName() >> 'deferred/shout'
            getURI() >> Optional.of(URI.create("$server.URL/deferred/shout"))
        }

        expect:
        context.getBean(DeferredFunctionClient).shout('hi').join() == 'HI'

        and: 'the executor too, when it is called for the type'
        new HttpFunctionExecutor<String, Deferred<String>>(context.conversionService, httpClient)
            .invoke(definition, 'hi', Argument.of(Deferred, String)).join() == 'HI'
    }

    void "a server WebSocket handler at #path is done, and fails, with the value"() {
        given:
        def webSocketClient = server.applicationContext.createBean(WebSocketClient, server.URL)
        def session = Flux.from(webSocketClient.connect(DeferredSocketClient, path)).blockFirst()

        when:
        session.send('hi')

        then: 'the error handler of the server is told'
        session.received.poll(5, TimeUnit.SECONDS) == 'server refused hi'

        cleanup:
        session?.close()
        webSocketClient?.close()

        where:
        path << ['/deferred-socket', '/both-socket']
    }

    void "a handler of an asynchronous client WebSocket is done, and fails, with the value"() {
        given:
        def webSocketClient = server.applicationContext.createBean(WebSocketClient, server.URL)
        def session = webSocketClient.toAsyncWebSocket().connect(DeferredHandlerClient, '/deferred-socket')
            .toCompletableFuture().get(5, TimeUnit.SECONDS)

        expect: 'the connect waited for the open handler'
        session.events.poll() == 'opened'

        when:
        session.send('hi')

        then:
        session.events.poll(5, TimeUnit.SECONDS) == 'client refused server refused hi'

        cleanup:
        session?.close()
        webSocketClient?.close()
    }

    void "a value that no converter accepts is refused"() {
        when:
        CompletionStages.from(ConversionService.SHARED, value)

        then:
        def e = thrown(IllegalStateException)
        e.message.contains('java.util.concurrent.CompletionStage')

        where:
        value << [null, new Object()]
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Observed {
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Singleton
    @InterceptorBean(Observed)
    static class ObservedInterceptor implements MethodInterceptor<Object, Object> {
        final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>()
        InterceptedMethod.ResultType resultType

        @Override
        Object intercept(MethodInvocationContext<Object, Object> context) {
            def method = InterceptedMethod.of(context, ConversionService.SHARED)
            resultType = method.resultType()
            try {
                if (context.parameterValues.contains('')) {
                    throw new IllegalArgumentException('nobody')
                }
                return method.handleResult(method.interceptResultAsCompletionStage().whenComplete { value, error ->
                    events << (error == null ? value as String : 'failed: ' + (error.cause ?: error).message)
                })
            } catch (Exception e) {
                return method.handleException(e)
            }
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Singleton
    static class DeferredService {
        @Observed
        Deferred<String> greet(String name) {
            Deferred.later { 'Hello ' + name }
        }

        @Observed
        Deferred<String> fail() {
            Deferred.later { throw new IllegalStateException('too late') }
        }
    }

    static interface RecoverableService {
        Deferred<String> recovered()

        Deferred<String> failed()
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Recoverable(api = RecoverableService)
    @Singleton
    static class FailingService implements RecoverableService {
        @Override
        Deferred<String> recovered() {
            Deferred.later { throw new IllegalStateException('primary') }
        }

        @Override
        Deferred<String> failed() {
            Deferred.later { throw new IllegalStateException('primary') }
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Fallback
    static class FallbackService implements RecoverableService {
        @Override
        Deferred<String> recovered() {
            Deferred.later { 'fallback' }
        }

        @Override
        Deferred<String> failed() {
            Deferred.later { throw new IllegalStateException('fallback') }
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Controller('/deferred')
    static class DeferredController {
        @Get(value = '/text', produces = 'text/plain')
        Deferred<String> text() {
            Deferred.later { 'text' }
        }

        @Get(value = '/nested', produces = 'text/plain')
        Deferred<HttpResponse<Deferred<String>>> nested() {
            Deferred.later { HttpResponse.ok(Deferred.later { 'nested' }) }
        }

        @Get(value = '/ready', produces = 'text/plain')
        CompletableFuture<HttpResponse<Deferred<String>>> ready() {
            CompletableFuture.completedFuture(HttpResponse.ok(Deferred.later { 'ready' }))
        }

        @Get(value = '/body', produces = 'text/plain')
        HttpResponse<Deferred<String>> body() {
            HttpResponse.ok(Deferred.later { 'body' })
        }

        @Get(value = '/mono', produces = 'text/plain')
        Mono<HttpResponse<Deferred<String>>> mono() {
            Mono.just(HttpResponse.ok(Deferred.later { 'mono' }))
        }

        @Get('/json')
        HttpResponse<Deferred<Map<String, String>>> json() {
            HttpResponse.ok(Deferred.later { [name: 'json'] })
        }

        @Get('/both-body')
        HttpResponse<Deferred.AndReactive<Map<String, String>>> bothBody() {
            HttpResponse.ok(new Deferred.AndReactive<>(Deferred.later { [name: 'both'] }))
        }

        @Get('/reactive-body')
        HttpResponse<Deferred<Map<String, String>>> reactiveBody() {
            HttpResponse.ok(new Deferred.AndReactive<>(Deferred.later { [name: 'reactive'] }))
        }

        @Get('/stage-body')
        HttpResponse<Deferred<Map<String, String>>> stageBody() {
            HttpResponse.ok(new Deferred.AndStage<>(Deferred.later { [name: 'stage'] }))
        }

        @Get('/reactive-stage')
        HttpResponse<Deferred<Map<String, String>>> reactiveStage() {
            HttpResponse.ok(new Deferred.OfReactiveStage<>(Deferred.later { [name: 'reactive stage'] }))
        }

        @Get('/hybrid-body')
        HttpResponse<Deferred.ReactiveFuture<Map<String, String>>> hybridBody() {
            HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid'] }.stage()))
        }

        @Get('/hybrid-nested')
        Deferred<HttpResponse<Deferred.ReactiveFuture<Map<String, String>>>> hybridNested() {
            Deferred.later { HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid nested'] }.stage())) }
        }

        @Get('/hybrid-mono')
        Mono<HttpResponse<Deferred.ReactiveFuture<Map<String, String>>>> hybridMono() {
            Mono.just(HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid mono'] }.stage())))
        }

        @Get('/hybrid-stage')
        HttpResponse<CompletionStage<Map<String, String>>> hybridStage() {
            HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid stage'] }.stage()))
        }

        @Get('/hybrid-stages')
        CompletionStage<HttpResponse<CompletionStage<Map<String, String>>>> hybridStages() {
            CompletableFuture.completedFuture(HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid stages'] }.stage())))
        }

        @Get('/hybrid-in-mono')
        Mono<HttpResponse<CompletionStage<Map<String, String>>>> hybridInMono() {
            Mono.just(HttpResponse.ok(Deferred.ReactiveFuture.of(Deferred.later { [name: 'hybrid in mono'] }.stage())))
        }

        @Get('/hybrid-flow')
        HttpResponse<CompletionStage<Map<String, String>>> hybridFlow() {
            def future = new Deferred.FlowFuture<Map<String, String>>()
            future.complete([name: 'hybrid flow'])
            HttpResponse.ok(future)
        }

        @Get('/null-body')
        HttpResponse<Deferred<String>> nullBody() {
            HttpResponse.ok(Deferred.later { null })
        }

        @Get('/failed-body')
        HttpResponse<Deferred<String>> failedBody() {
            HttpResponse.ok(Deferred.later { throw new IllegalStateException('conflict') })
        }

        @Get(value = '/both', produces = 'text/plain')
        Deferred.AndReactive<String> both(HttpRequest<?> request) {
            new Deferred.AndReactive<>(Deferred.later { 'both' + request.getAttribute('by', String).orElse('') })
        }

        @Get(value = '/both-around', produces = 'text/plain')
        String bothAround() {
            'both-around'
        }

        @Get('/void')
        Deferred<Void> nothing() {
            Deferred.later { null }
        }

        @Get('/null')
        Deferred<String> missing() {
            Deferred.later { null }
        }

        @Get('/failed')
        Deferred<String> failed() {
            Deferred.later { throw new IllegalStateException('conflict') }
        }

        @Error
        Deferred<HttpResponse<String>> onFailure(IllegalStateException e) {
            Deferred.later { HttpResponse.<String> status(HttpStatus.CONFLICT).body(e.message) }
        }

        @Get(value = '/filtered', produces = 'text/plain')
        String filtered(HttpRequest<?> request) {
            'filtered' + request.getAttribute('by', String).orElse('')
        }

        @Get(value = '/replaced', produces = 'text/plain')
        String replaced() {
            'replaced'
        }

        @Get(value = '/replaced-both', produces = 'text/plain')
        String replacedBoth() {
            'replaced-both'
        }

        @Get(value = '/around', produces = 'text/plain')
        String around() {
            'around'
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/filtered')
    static class DeferredFilter {
        @RequestFilter
        Deferred<Void> before(HttpRequest<?> request) {
            Deferred.later {
                request.setAttribute('by', ' by request')
                null
            }
        }

        @ResponseFilter
        Deferred<MutableHttpResponse<?>> after(MutableHttpResponse<?> response) {
            Deferred.later { response.body(response.body().toString() + ' by response') }
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/both')
    static class BothFilter {
        @RequestFilter
        Deferred.AndReactive<Void> before(HttpRequest<?> request) {
            new Deferred.AndReactive<>(Deferred.later {
                request.setAttribute('by', ' by request')
                null
            })
        }

        @ResponseFilter
        Deferred.AndReactive<MutableHttpResponse<?>> after(MutableHttpResponse<?> response) {
            new Deferred.AndReactive<>(Deferred.later { response.body(response.body().toString() + ' by response') })
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/both-around')
    static class BothAroundFilter {
        @RequestFilter
        Deferred.AndReactive<MutableHttpResponse<?>> around(FilterContinuation<Publisher<MutableHttpResponse<?>>> continuation) {
            new Deferred.AndReactive<>(Deferred.of(Mono.from(continuation.proceed())
                .map { it.body(it.body().toString() + ' by continuation') }.toFuture()))
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/around')
    static class DeferredAroundFilter {
        @RequestFilter
        Deferred<MutableHttpResponse<?>> around(FilterContinuation<CompletableFuture<MutableHttpResponse<?>>> continuation) {
            Deferred.of(continuation.proceed().thenApply { it.body(it.body().toString() + ' by continuation') })
        }
    }

    static class ReplacedRequest extends HttpRequestWrapper<Object> {
        ReplacedRequest(HttpRequest<?> delegate) {
            super((HttpRequest<Object>) delegate)
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/replaced')
    static class ReplacingFilter {
        @RequestFilter
        Deferred<MutableHttpResponse<?>> around(HttpRequest<?> request, FilterContinuation<Publisher<MutableHttpResponse<?>>> continuation) {
            Deferred.of(Mono.from(continuation.request(new ReplacedRequest(request)).proceed()).toFuture())
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter('/deferred/replaced-both')
    static class ReplacingBothFilter {
        @RequestFilter
        Deferred.AndReactive<MutableHttpResponse<?>> around(HttpRequest<?> request, FilterContinuation<Publisher<MutableHttpResponse<?>>> continuation) {
            new Deferred.AndReactive<>(Deferred.of(Mono.from(continuation.request(new ReplacedRequest(request)).proceed()).toFuture()))
        }
    }

    /** Runs after the filters that replace the request. */
    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerFilter(['/deferred/replaced', '/deferred/replaced-both'])
    @Order(-100)
    static class RequestObserver {
        @ResponseFilter
        void after(HttpRequest<?> request, MutableHttpResponse<?> response) {
            response.header('X-Request', request instanceof ReplacedRequest ? 'replaced' : 'original')
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @Client('/deferred')
    static interface DeferredClient {
        @Get(value = '/text', consumes = 'text/plain')
        Deferred<String> text()

        @Get(value = '/text', consumes = 'text/plain')
        Deferred<HttpResponse<String>> response()

        @Get('/failed')
        Deferred<String> failed()
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @FunctionClient
    static interface DeferredFunctionClient {
        @Named('deferred/shout')
        Deferred<String> shout(String text)
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @FunctionBean('deferred/shout')
    static class ShoutFunction implements Function<String, String> {
        @Override
        String apply(@Body String text) {
            text.toUpperCase()
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerWebSocket('/deferred-socket')
    static class DeferredSocket {
        @OnMessage
        Deferred<String> onMessage(String message) {
            Deferred.later { throw new IllegalStateException('refused ' + message) }
        }

        @OnError
        void onError(IllegalStateException e, WebSocketSession session) {
            session.sendAsync('server ' + e.message)
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ServerWebSocket('/both-socket')
    static class BothSocket {
        @OnMessage
        Deferred.AndReactive<String> onMessage(String message) {
            new Deferred.AndReactive<>(Deferred.later { throw new IllegalStateException('refused ' + message) })
        }

        @OnError
        void onError(IllegalStateException e, WebSocketSession session) {
            session.sendAsync('server ' + e.message)
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ClientWebSocket
    static abstract class DeferredSocketClient implements AutoCloseable {
        final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>()

        abstract void send(String message)

        @OnMessage
        void onMessage(String message) {
            received << message
        }
    }

    @Requires(property = 'spec.name', value = 'DeclaredAsyncTypeSpec')
    @ClientWebSocket('/deferred-socket')
    static abstract class DeferredHandlerClient implements AutoCloseable {
        final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>()

        abstract void send(String message)

        @OnOpen
        Deferred<Void> onOpen() {
            Deferred.later {
                events << 'opened'
                null
            }
        }

        @OnMessage
        Deferred<Void> onMessage(String message) {
            Deferred.later { throw new IllegalStateException('refused ' + message) }
        }

        @OnError
        void onError(IllegalStateException e) {
            events << 'client ' + e.message
        }
    }
}
