package io.micronaut.http.client.filter

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Order
import io.micronaut.core.order.Ordered
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Filter
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.filter.ClientFilterChain
import io.micronaut.http.filter.HttpClientFilter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.ConcurrentLinkedQueue

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/12019')
class FilterMethodDefaultOrderSpec extends Specification {
    static final String SPEC_NAME = 'FilterMethodDefaultOrderSpec'

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': SPEC_NAME])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "#side filter methods without an order have the order 0"() {
        given:
        Events events = server.applicationContext.getBean(Events)
        events.log.clear()

        when:
        client.toBlocking().retrieve('/filter-default-order')
        List<String> requests = events.of("$side request")
        List<String> responses = events.of("$side response")
        if (side == 'client') {
            // client filters are sorted in reverse order, so the highest order runs first
            requests = requests.reverse()
            responses = responses.reverse()
        }

        then: 'the filters with an order run around those without one, which have the same order'
        requests.size() == 7
        requests[0..1] == ['class -2', 'method -1']
        requests[2..3] as Set == ['default', 'legacy default'] as Set
        requests[4..6] == ['method 1', 'class 2', 'ordered 3']

        and: 'response filters run in the opposite order'
        responses == ['ordered 3', 'class 2', 'method 1', 'default', 'method -1', 'class -2']

        where:
        side << ['server', 'client']
    }

    @Singleton
    @Requires(property = 'spec.name', value = SPEC_NAME)
    static class Events {
        final Queue<String> log = new ConcurrentLinkedQueue<>()

        void add(String type, String name) {
            log.add(type + ': ' + name)
        }

        List<String> of(String type) {
            log.findAll { it.startsWith(type + ': ') }.collect { it.substring(type.length() + 2) }
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Controller('/filter-default-order')
    static class OrderController {
        @Get(produces = MediaType.TEXT_PLAIN)
        String index() {
            'ok'
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    static class ServerDefaultFilter {
        private final Events events

        ServerDefaultFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('server request', 'default')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('server response', 'default')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    static class ServerMethodBeforeFilter {
        private final Events events

        ServerMethodBeforeFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        @Order(-1)
        void request(HttpRequest<?> request) {
            events.add('server request', 'method -1')
        }

        @ResponseFilter
        @Order(-1)
        void response(HttpResponse<?> response) {
            events.add('server response', 'method -1')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    static class ServerMethodAfterFilter {
        private final Events events

        ServerMethodAfterFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        @Order(1)
        void request(HttpRequest<?> request) {
            events.add('server request', 'method 1')
        }

        @ResponseFilter
        @Order(1)
        void response(HttpResponse<?> response) {
            events.add('server response', 'method 1')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    @Order(-2)
    static class ServerClassBeforeFilter {
        private final Events events

        ServerClassBeforeFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('server request', 'class -2')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('server response', 'class -2')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    @Order(2)
    static class ServerClassAfterFilter {
        private final Events events

        ServerClassAfterFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('server request', 'class 2')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('server response', 'class 2')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ServerFilter('/filter-default-order')
    static class ServerOrderedFilter implements Ordered {
        private final Events events

        ServerOrderedFilter(Events events) {
            this.events = events
        }

        @Override
        int getOrder() {
            3
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('server request', 'ordered 3')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('server response', 'ordered 3')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Filter('/filter-default-order')
    static class ServerLegacyFilter implements HttpServerFilter {
        private final Events events

        ServerLegacyFilter(Events events) {
            this.events = events
        }

        @Override
        Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
            events.add('server request', 'legacy default')
            chain.proceed(request)
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    static class ClientDefaultFilter {
        private final Events events

        ClientDefaultFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('client request', 'default')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('client response', 'default')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    static class ClientMethodBeforeFilter {
        private final Events events

        ClientMethodBeforeFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        @Order(-1)
        void request(HttpRequest<?> request) {
            events.add('client request', 'method -1')
        }

        @ResponseFilter
        @Order(-1)
        void response(HttpResponse<?> response) {
            events.add('client response', 'method -1')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    static class ClientMethodAfterFilter {
        private final Events events

        ClientMethodAfterFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        @Order(1)
        void request(HttpRequest<?> request) {
            events.add('client request', 'method 1')
        }

        @ResponseFilter
        @Order(1)
        void response(HttpResponse<?> response) {
            events.add('client response', 'method 1')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    @Order(-2)
    static class ClientClassBeforeFilter {
        private final Events events

        ClientClassBeforeFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('client request', 'class -2')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('client response', 'class -2')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    @Order(2)
    static class ClientClassAfterFilter {
        private final Events events

        ClientClassAfterFilter(Events events) {
            this.events = events
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('client request', 'class 2')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('client response', 'class 2')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @ClientFilter('/filter-default-order')
    static class ClientOrderedFilter implements Ordered {
        private final Events events

        ClientOrderedFilter(Events events) {
            this.events = events
        }

        @Override
        int getOrder() {
            3
        }

        @RequestFilter
        void request(HttpRequest<?> request) {
            events.add('client request', 'ordered 3')
        }

        @ResponseFilter
        void response(HttpResponse<?> response) {
            events.add('client response', 'ordered 3')
        }
    }

    @Requires(property = 'spec.name', value = SPEC_NAME)
    @Filter('/filter-default-order')
    static class ClientLegacyFilter implements HttpClientFilter {
        private final Events events

        ClientLegacyFilter(Events events) {
            this.events = events
        }

        @Override
        Publisher<? extends HttpResponse<?>> doFilter(MutableHttpRequest<?> request, ClientFilterChain chain) {
            events.add('client request', 'legacy default')
            chain.proceed(request)
        }
    }
}
