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
     * What a method declares that only waits for the downstream.
     */
    private static final Map<ReturnType<?>, Closure<?>> VOIDS = [
        (ReturnType.of(void))                               : { CompletableFuture it -> it.get(5, TimeUnit.SECONDS); null },
        (ReturnType.of(CompletionStage, Argument.of(Void))) : { CompletableFuture it -> it.thenApply { null } },
        (ReturnType.of(Publisher, Argument.of(Void)))       : { CompletableFuture it -> Mono.fromFuture(it).then() },
        (ReturnType.of(ExecutionFlow, Argument.of(Void)))   : { CompletableFuture it -> CompletableFutureExecutionFlow.just(it.thenApply { null }) },
    ]

    private final HttpRequest<?> original = HttpRequest.GET("/original")
    private final HttpRequest<?> replaced = HttpRequest.GET("/replaced")
    private final HttpResponse<?> downstream = HttpResponse.ok("downstream")
    private final Element initial = new Element()
    private final Element changed = new Element()

    private int calls
    private HttpRequest<?> seenRequest
    private Element seenElement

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
        [returned, continuationType, later] << [VOIDS.entrySet(), CONTINUATIONS.keySet(), [false, true]].combinations().findAll { isAccepted(it[0].key, it[1]) }
        returnType = returned.key
        returns = returnType.asArgument().getTypeString(true)
        convert = returned.value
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

    void "a response filter sees the last request a blocking continuation proceeded with"() {
        given:
        def retried = HttpRequest.GET("/retried")
        List<HttpRequest<?>> requests = []

        when:
        def response = run(ReturnType.of(HttpResponse), HttpResponse, { HttpRequest<?> request ->
            requests.add(request)
            ExecutionFlow.just(requests.size() == 1 ? HttpResponse.unauthorized() : downstream)
        }) { FilterContinuation<HttpResponse<?>> continuation ->
            continuation.request(replaced).proceed()
            continuation.request(retried).proceed()
        }
        then:
        response.is(downstream)
        requests == [replaced, retried]
        seenRequest.is(retried)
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
        List<GenericHttpFilter> filters = [
            filter(true, ReturnType.of(void), [Argument.of(HttpRequest)]) { HttpRequest<?> request ->
                seenRequest = request
                seenElement = PropagatedContext.getOrEmpty().find(Element).orElse(null)
                null
            },
            filter(false, returnType, [Argument.of(FilterContinuation, continuationType)], method),
            filter(false, ReturnType.of(void), [Argument.of(MutablePropagatedContext)]) { MutablePropagatedContext context ->
                context.replace(initial, changed)
                null
            }
        ]
        new FilterRunner(filters, (request, context) -> {
            calls++
            route.call(request)
        }).run(original, PropagatedContext.empty().plus(initial)).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    private static boolean isAccepted(ReturnType<?> returnType, Class<?> continuationType) {
        try {
            filter(false, returnType, [Argument.of(FilterContinuation, continuationType)]) { FilterContinuation<?> it -> null }
            true
        } catch (IllegalArgumentException ignored) {
            // the filter would complete before the downstream produced the response
            false
        }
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
}
