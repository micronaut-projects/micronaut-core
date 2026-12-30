package io.micronaut.http.filter

import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationUtil
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.execution.CompletableFutureExecutionFlow
import io.micronaut.core.execution.ExecutionFlow
import io.micronaut.core.propagation.MutablePropagatedContext
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.type.Argument
import io.micronaut.core.type.ReturnType
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.bind.DefaultRequestBinderRegistry
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * What runs after a filter method with a continuation sees the request it proceeded with, and the
 * response and propagated context of the downstream, whatever the method returns and its
 * continuation yields.
 */
class FilterContinuationContextSpec extends Specification {

    /**
     * What a continuation yields, and how to wait for it.
     */
    private static final Map<Class<?>, Closure<CompletableFuture<HttpResponse<?>>>> CONTINUATIONS = [
        (HttpResponse)   : { it -> CompletableFuture.completedFuture(it) },
        (ExecutionFlow)  : { ExecutionFlow it -> it.toCompletableFuture() },
        (Publisher)      : { Publisher it -> Mono.from(it).toFuture() },
        (CompletionStage): { CompletionStage it -> it.toCompletableFuture() },
    ]

    /**
     * What a method that returns a response declares, and how it returns it. All but the first can
     * return none.
     */
    private static final Map<ReturnType<?>, Closure<?>> RESPONSES = [
        (ReturnType.of(HttpResponse))                                                     : { CompletableFuture it -> it.get(5, TimeUnit.SECONDS) },
        (ReturnType.of(Optional, Argument.of(HttpResponse)))                              : { CompletableFuture it -> Optional.ofNullable(it.get(5, TimeUnit.SECONDS)) },
        (ReturnType.of(ExecutionFlow, Argument.of(HttpResponse)))                         : { CompletableFuture it -> CompletableFutureExecutionFlow.just(it) },
        (ReturnType.of(Publisher, Argument.of(HttpResponse)))                             : { CompletableFuture it -> Mono.fromFuture(it) },
        (ReturnType.of(CompletionStage, nullable(HttpResponse)))                          : { CompletableFuture it -> it },
        (ReturnType.of(CompletionStage, Argument.of(Optional, Argument.of(HttpResponse)))): { CompletableFuture it -> it.thenApply { Optional.ofNullable(it) } },
    ]

    /**
     * What a method declares that only waits for the downstream, and how it does. With a
     * continuation that yields a flow or a stage it has to return the response, or a flow.
     */
    private static final Map<ReturnType<?>, Closure<?>> VOIDS = [
        (ReturnType.of(void))                               : { CompletableFuture it -> it.get(5, TimeUnit.SECONDS); null },
        (ReturnType.of(CompletionStage, Argument.of(Void))) : { CompletableFuture it -> it.thenApply { null } },
        (ReturnType.of(Publisher, Argument.of(Void)))       : { CompletableFuture it -> Mono.fromFuture(it).then() },
        (ReturnType.of(ExecutionFlow, Argument.of(Void)))   : { CompletableFuture it -> CompletableFutureExecutionFlow.just(it.thenApply { null }) },
    ]

    /**
     * The continuations a method that only waits for the downstream can have.
     */
    private static final Map<Class<?>, List<Class<?>>> VOID_CONTINUATIONS = [
        (void)           : [HttpResponse, Publisher],
        (CompletionStage): [HttpResponse, Publisher],
        (Publisher)      : [HttpResponse, Publisher],
        (ExecutionFlow)  : [HttpResponse, Publisher, ExecutionFlow, CompletionStage],
    ]

    private final HttpRequest<?> original = HttpRequest.GET("/original")
    private final HttpRequest<?> replaced = HttpRequest.GET("/replaced")
    private final HttpResponse<?> downstream = HttpResponse.ok("downstream")
    private final Element initial = new Element()
    private final Element changed = new Element()

    private int calls
    private HttpRequest<?> seenRequest
    private Element seenElement
    private List<Added> seenAdded
    private List<Added> routeAdded

    void "a method that returns #returns with a continuation of #continuationType.simpleName completes its context, later: #later"() {
        given:
        def other = HttpResponse.ok("other")

        when: 'the method returns the response of the downstream'
        def response = run(returnType, continuationType, later) { convert(proceed(continuationType, it)) }
        then:
        response.is(downstream)
        completedByDownstream()

        when: 'it returns another response'
        response = run(returnType, continuationType, later) { convert(proceed(continuationType, it).thenApply { other }) }
        then:
        response.is(other)
        completedByDownstream()

        when: 'it returns none, if it can'
        if (returnType.type != HttpResponse) {
            response = run(returnType, continuationType, later) { convert(proceed(continuationType, it).thenApply { null }) }
            assert response.is(downstream)
        }
        then:
        completedByDownstream()

        where:
        [returned, continuationType, later] << [RESPONSES.entrySet(), CONTINUATIONS.keySet(), [false, true]].combinations()
        returnType = returned.key
        returns = returnType.asArgument().getTypeString(true)
        convert = returned.value
    }

    void "a method that returns #returns with a continuation of #continuationType.simpleName completes its context without a response, later: #later"() {
        when:
        def response = run(returnType, continuationType, later) { convert(proceed(continuationType, it)) }
        then:
        response.is(downstream)
        completedByDownstream()

        where:
        [returned, continuationType, later] << [VOIDS.entrySet(), CONTINUATIONS.keySet(), [false, true]].combinations().findAll { it[1] in VOID_CONTINUATIONS[it[0].key.type] }
        returnType = returned.key
        returns = returnType.asArgument().getTypeString(true)
        convert = returned.value
    }

    void "a method that returns #returns cannot have a continuation of #continuationType.simpleName"() {
        when:
        filter(false, returnType, [Argument.of(FilterContinuation, continuationType)]) { FilterContinuation<?> it -> null }

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('must return the response')

        where:
        [returnType, continuationType] << [VOIDS.keySet(), CONTINUATIONS.keySet()].combinations().findAll { !(it[1] in VOID_CONTINUATIONS[it[0].type]) }
        returns = returnType.asArgument().getTypeString(true)
    }

    void "a method that returns #returns with a continuation of #continuationType.simpleName keeps what it and the downstream added to the context, later: #later, replaces the request: #replace"() {
        given:
        def before = new Added('before')
        def after = new Added('after')
        def proceedWith = { FilterContinuation<?> continuation ->
            CONTINUATIONS[continuationType].call((replace ? continuation.request(replaced) : continuation).proceed())
        }

        when: 'the method changes the context before it proceeds'
        def response = run(returnType, continuationType, later) { FilterContinuation<?> continuation, MutablePropagatedContext context ->
            context.add(before)
            convert(proceedWith(continuation))
        }
        then:
        response.is(downstream)
        routeAdded == [before]
        seenAdded == [before]
        seenElement.is(changed)

        when: 'it changes the context once the downstream completed'
        response = run(returnType, continuationType, later) { FilterContinuation<?> continuation, MutablePropagatedContext context ->
            convert(proceedWith(continuation).thenApply { context.add(after); it })
        }
        then:
        response.is(downstream)
        routeAdded == []
        seenAdded == [after]

        where:
        [returned, continuationType, later, replace] << [RESPONSES.entrySet(), CONTINUATIONS.keySet(), [false, true], [false, true]].combinations()
        returnType = returned.key
        returns = returnType.asArgument().getTypeString(true)
        convert = returned.value
    }

    void "a method that returns #returns and proceeds with a continuation of #continuationType.simpleName in a scope gives its context to the downstream, later: #later, replaces the request: #replace"() {
        given:
        def scoped = new Added('scoped')

        when:
        def response = run(returnType, continuationType, later) { FilterContinuation<?> continuation ->
            convert(inScope(scoped) {
                CONTINUATIONS[continuationType].call((replace ? continuation.request(replaced) : continuation).proceed())
            })
        }
        then:
        response.is(downstream)
        routeAdded == [scoped]
        seenAdded == [scoped]
        seenElement.is(changed)

        where:
        [returned, continuationType, later, replace] << [RESPONSES.entrySet(), CONTINUATIONS.keySet(), [false, true], [false, true]].combinations()
        returnType = returned.key
        returns = returnType.asArgument().getTypeString(true)
        convert = returned.value
    }

    void "a blocking continuation takes the context of the scope that #called was called in"() {
        given:
        def scoped = new Added('scoped')

        when:
        def response = run(ReturnType.of(HttpResponse), HttpResponse, false) { FilterContinuation<HttpResponse<?>> continuation ->
            called == 'request()'
                ? inScope(scoped) { continuation.request(replaced) }.proceed()
                : continuation.request(replaced).with { next -> inScope(scoped) { next.proceed() } }
        }
        then:
        response.is(downstream)
        routeAdded == [scoped]
        seenAdded == [scoped]
        seenElement.is(changed)

        where:
        called << ['request()', 'proceed()']
    }

    void "a response returned without proceeding keeps the request given to a continuation of #continuationType.simpleName"() {
        given:
        def own = HttpResponse.ok("own")

        when:
        def response = run(ReturnType.of(HttpResponse), continuationType, false) { FilterContinuation<?> continuation ->
            continuation.request(replaced)
            own
        }
        then:
        response.is(own)
        calls == 0
        seenRequest.is(replaced)
        seenElement.is(initial)

        where:
        continuationType << CONTINUATIONS.keySet()
    }

    void "a filter that proceeds again with a blocking continuation keeps what it added to the context and the last request"() {
        given:
        def retried = HttpRequest.GET("/retried")
        def first = new Added('first')
        def second = new Added('second')
        List<HttpRequest<?>> requests = []
        List<List<Added>> added = []
        Closure<ExecutionFlow<HttpResponse<?>>> route = { HttpRequest<?> request ->
            requests.add(request)
            added.add(routeAdded)
            ExecutionFlow.just(requests.size() == 1 ? HttpResponse.unauthorized() : downstream)
        }

        when: 'it only changes the context before it proceeds first'
        def response = run(ReturnType.of(HttpResponse), HttpResponse, route) { FilterContinuation<HttpResponse<?>> continuation, MutablePropagatedContext context ->
            context.add(first)
            continuation.request(replaced).proceed()
            continuation.request(retried).proceed()
        }
        then:
        response.is(downstream)
        requests == [replaced, retried]
        added == [[first], [first]]
        seenRequest.is(retried)
        seenAdded == [first]

        when: 'it changes the context before it proceeds again too'
        requests.clear()
        added.clear()
        response = run(ReturnType.of(HttpResponse), HttpResponse, route) { FilterContinuation<HttpResponse<?>> continuation, MutablePropagatedContext context ->
            context.add(first)
            continuation.request(replaced).proceed()
            context.add(second)
            continuation.request(retried).proceed()
        }
        then:
        response.is(downstream)
        // the last one is first
        added == [[first], [second, first]]
        seenAdded == [second, first]

        when: 'it proceeds again with the first continuation'
        requests.clear()
        added.clear()
        response = run(ReturnType.of(HttpResponse), HttpResponse, route) { FilterContinuation<HttpResponse<?>> continuation, MutablePropagatedContext context ->
            def next = continuation.request(replaced)
            context.add(first)
            next.proceed()
            continuation.proceed()
        }
        then:
        response.is(downstream)
        requests == [replaced, replaced]
        added == [[first], [first]]
        seenAdded == [first]
    }

    private boolean completedByDownstream() {
        assert calls == 1
        assert seenRequest.is(replaced)
        assert seenElement.is(changed)
        true
    }

    private CompletableFuture<HttpResponse<?>> proceed(Class<?> continuationType, FilterContinuation<?> continuation) {
        CONTINUATIONS[continuationType].call(continuation.request(replaced).proceed())
    }

    private HttpResponse<?> run(ReturnType<?> returnType, Class<?> continuationType, boolean later, Closure<?> method) {
        run(returnType, continuationType, {
            later
                ? CompletableFutureExecutionFlow.just(CompletableFuture.supplyAsync({ downstream }, CompletableFuture.delayedExecutor(10, TimeUnit.MILLISECONDS)))
                : ExecutionFlow.just(downstream)
        }, method)
    }

    private HttpResponse<?> run(ReturnType<?> returnType, Class<?> continuationType, Closure<ExecutionFlow<HttpResponse<?>>> route, Closure<?> method) {
        calls = 0
        seenRequest = null
        seenElement = null
        seenAdded = null
        routeAdded = null
        List<GenericHttpFilter> filters = [
            filter(true, ReturnType.of(void), [Argument.of(HttpRequest)]) { HttpRequest<?> request ->
                seenRequest = request
                seenElement = PropagatedContext.getOrEmpty().find(Element).orElse(null)
                seenAdded = added()
                null
            },
            filter(false, returnType, [Argument.of(FilterContinuation, continuationType), Argument.of(MutablePropagatedContext)].take(method.maximumNumberOfParameters), method),
            filter(false, ReturnType.of(void), [Argument.of(MutablePropagatedContext)]) { MutablePropagatedContext context ->
                context.replace(initial, changed)
                null
            }
        ]
        new FilterRunner(filters, (request, context) -> {
            calls++
            routeAdded = context.findAll(Added).toList()
            route.call(request)
        }).run(original, PropagatedContext.empty().plus(initial)).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    private static <T> T inScope(PropagatedContextElement element, Closure<T> call) {
        PropagatedContext.getOrEmpty().plus(element).propagate({ call.call() } as Supplier<T>)
    }

    private static List<Added> added() {
        PropagatedContext.getOrEmpty().findAll(Added).toList()
    }

    private static Argument<?> nullable(Class<?> type) {
        def metadata = new MutableAnnotationMetadata()
        metadata.addDeclaredAnnotation(AnnotationUtil.NULLABLE, [:])
        Argument.of(type, (AnnotationMetadata) metadata, new Argument[0])
    }

    private static GenericHttpFilter filter(boolean response, ReturnType<?> returnType, List<Argument> arguments, Closure<?> method) {
        MethodFilter.prepareFilterMethod(ConversionService.SHARED, null, new LambdaExecutable(method, arguments.toArray(new Argument[0]), returnType), response, new FilterOrder.Fixed(0), new DefaultRequestBinderRegistry(ConversionService.SHARED), null)
    }

    static class Element implements PropagatedContextElement {
    }

    static class Added implements PropagatedContextElement {
        final String name

        Added(String name) {
            this.name = name
        }

        @Override
        String toString() {
            name
        }
    }
}
