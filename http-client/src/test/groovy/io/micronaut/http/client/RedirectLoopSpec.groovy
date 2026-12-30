package io.micronaut.http.client

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Filter
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.client.exceptions.HttpClientException
import io.micronaut.http.filter.ClientFilterChain
import io.micronaut.http.filter.HttpClientFilter
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicInteger

class RedirectLoopSpec extends Specification {
    void "netty client enforces configurable max redirect depth"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'spec.name': 'RedirectLoopSpec',
                'micronaut.http.client.max-redirects': 3,
        ])
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        HttpClient client = context.createBean(HttpClient, server.getURL())

        when:
        client.toBlocking().retrieve(HttpRequest.GET('/redirect/loop').header('X-Redirect-Count', '0'))

        then:
        HttpClientException e = thrown()
        e.message == 'Maximum number of redirects exceeded at redirect count: 4'

        cleanup:
        client.close()
        server.close()
        context.close()
    }

    void "netty client enforces max redirect depth when a client filter continues with a new request"(String filterProperty) {
        given:
        ApplicationContext context = ApplicationContext.run([
                'spec.name': 'RedirectLoopSpec',
                (filterProperty): true,
                'micronaut.http.client.max-redirects': 3,
        ])
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        RedirectLoopController controller = context.getBean(RedirectLoopController)
        HttpClient client = context.createBean(HttpClient, server.getURL())

        when:
        client.toBlocking().retrieve(HttpRequest.GET('/redirect/bounded-loop'))

        then:
        HttpClientException e = thrown()
        e.message == 'Maximum number of redirects exceeded at redirect count: 4'
        controller.boundedLoopHits.get() == 4

        cleanup:
        client.close()
        server.close()
        context.close()

        where:
        filterProperty << ['redirect-loop.replacing-filter', 'redirect-loop.replacing-method-filter']
    }

    @Requires(property = 'spec.name', value = 'RedirectLoopSpec')
    @Controller('/redirect')
    static class RedirectLoopController {
        @Get('/loop')
        HttpResponse<?> loop(HttpRequest<?> request) {
            int redirectCount = Integer.parseInt(request.headers.get('X-Redirect-Count') ?: '0')
            HttpResponse.redirect(java.net.URI.create('/redirect/loop'))
                    .header('X-Redirect-Count', Integer.toString(redirectCount + 1))
        }

        final AtomicInteger boundedLoopHits = new AtomicInteger()

        @Get('/bounded-loop')
        HttpResponse<?> boundedLoop() {
            // stop eventually so that a client that ignores max-redirects does not loop forever
            if (boundedLoopHits.incrementAndGet() > 20) {
                return HttpResponse.ok('loop not stopped by the client')
            }
            HttpResponse.redirect(java.net.URI.create('/redirect/bounded-loop'))
        }
    }

    @Requires(property = 'spec.name', value = 'RedirectLoopSpec')
    @Requires(property = 'redirect-loop.replacing-filter', value = 'true')
    @Filter('/redirect/**')
    static class ReplacingRequestFilter implements HttpClientFilter {
        @Override
        Publisher<? extends HttpResponse<?>> doFilter(MutableHttpRequest<?> request, ClientFilterChain chain) {
            // continue with a fresh request object that has none of the original request's attributes
            chain.proceed(HttpRequest.create(request.method, request.uri.toString()))
        }
    }

    @Requires(property = 'spec.name', value = 'RedirectLoopSpec')
    @Requires(property = 'redirect-loop.replacing-method-filter', value = 'true')
    @ClientFilter('/redirect/**')
    static class ReplacingRequestMethodFilter {
        @RequestFilter
        HttpRequest<?> replace(HttpRequest<?> request) {
            // continue with a fresh request object that has none of the original request's attributes
            HttpRequest.create(request.method, request.uri.toString())
        }
    }
}
