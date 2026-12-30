package io.micronaut.http.server.netty.mdc

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.propagation.slf4j.MdcPropagationContext
import io.micronaut.core.order.Ordered
import io.micronaut.core.propagation.MutablePropagatedContext
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Filter
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import org.reactivestreams.Publisher
import org.slf4j.MDC
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.function.Supplier

import static io.micronaut.http.annotation.Filter.MATCH_ALL_PATTERN

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/4029')
class MdcFilterLeakSpec extends Specification {

    static final String TRACKING_ID = 'trackingId'
    static final String TRACKING_HEADER = 'X-TrackingId'

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            'spec.name'                                      : 'MdcFilterLeakSpec',
            // every request shares one event loop thread
            'micronaut.netty.event-loops.default.num-threads': 1
    ])

    @Shared
    @AutoCleanup
    HttpClient client = HttpClient.create(embeddedServer.URL)

    void 'MDC propagated by a high priority filter does not leak into other requests: #path'() {
        given:
        def entry = embeddedServer.applicationContext.getBean(EntryFilter)
        entry.seen.clear()
        def ids = (1..20).collect { "$path-$it".toString() }

        when: 'requests run one after the other'
        def sequential = ids.collect { client.toBlocking().retrieve(request(path, it)) }

        then:
        sequential == ids

        when: 'requests overlap'
        def overlapping = Flux.fromIterable(ids)
                .flatMapSequential({ id -> client.retrieve(request(path, id)) }, ids.size())
                .collectList()
                .block()

        then:
        overlapping == ids

        and: 'no request started with the MDC of another one'
        entry.seen.size() == ids.size() * 2
        entry.seen.every { it.isEmpty() }

        where:
        path << ['/mdc-leak/method/event-loop', '/mdc-leak/method/blocking',
                 '/mdc-leak/legacy/event-loop', '/mdc-leak/legacy/blocking']
    }

    private static HttpRequest<?> request(String path, String id) {
        HttpRequest.GET(path).header(TRACKING_HEADER, id)
    }

    @Controller('/mdc-leak/{filter}')
    @Requires(property = 'spec.name', value = 'MdcFilterLeakSpec')
    static class TheController {
        @Get('/event-loop')
        String eventLoop(String filter) {
            return MDC.get(TRACKING_ID)
        }

        @Get('/blocking')
        @ExecuteOn(TaskExecutors.BLOCKING)
        String blocking(String filter) {
            // let the other requests reach the event loop meanwhile
            Thread.sleep(20)
            return MDC.get(TRACKING_ID)
        }
    }

    @Filter(MATCH_ALL_PATTERN)
    @Requires(property = 'spec.name', value = 'MdcFilterLeakSpec')
    static class EntryFilter implements HttpServerFilter {
        final Queue<Map<String, String>> seen = new ConcurrentLinkedQueue<>()

        @Override
        Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            seen.add(MDC.copyOfContextMap ?: [:])
            return chain.proceed(request)
        }

        @Override
        int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE
        }
    }

    @ServerFilter('/mdc-leak/method/**')
    @Requires(property = 'spec.name', value = 'MdcFilterLeakSpec')
    static class MethodMdcFilter implements Ordered {
        @RequestFilter
        void filterRequest(HttpRequest<?> request, MutablePropagatedContext mutablePropagatedContext) {
            try {
                MDC.put(TRACKING_ID, request.headers.get(TRACKING_HEADER))
                mutablePropagatedContext.add(new MdcPropagationContext())
            } finally {
                MDC.remove(TRACKING_ID)
            }
        }

        @Override
        int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 100
        }
    }

    @Filter('/mdc-leak/legacy/**')
    @Requires(property = 'spec.name', value = 'MdcFilterLeakSpec')
    static class LegacyMdcFilter implements HttpServerFilter {
        @Override
        Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            try {
                MDC.put(TRACKING_ID, request.headers.get(TRACKING_HEADER))
                Supplier<Publisher<MutableHttpResponse<?>>> proceed = () -> chain.proceed(request)
                return PropagatedContext.getOrEmpty().plus(new MdcPropagationContext()).propagate(proceed)
            } finally {
                MDC.remove(TRACKING_ID)
            }
        }

        @Override
        int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 100
        }
    }
}
