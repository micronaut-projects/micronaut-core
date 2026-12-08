package io.micronaut.http.client.jdk

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.HttpVersion
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.ClientFilter
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.http.cookie.Cookie
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A retried exchange of the JDK client, with the Netty client on the classpath too: the request of
 * every attempt keeps the cookies of the caller and the one a filter adds, and the first attempt
 * fails with a 503 so that the second is sent from the copy.
 */
class JdkRetryCookieSpec extends Specification {

    static final Map<String, List<String>> COOKIES = new ConcurrentHashMap<>()
    static final Map<String, Integer> CALLS = new ConcurrentHashMap<>()

    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'JdkRetryCookieSpec'])

    def 'a retried JDK exchange keeps the cookies of the caller and of a filter on every attempt'() {
        given:
        def id = UUID.randomUUID().toString()
        def clients = ApplicationContext.run([
            'spec.name'                                          : 'JdkRetryCookieSpec',
            'micronaut.retry.policies.fast.delay'                : '10ms',
            'micronaut.retry.policies.fast.attempts'             : 5,
            'micronaut.http.services.retrying.url'               : server.URL.toString(),
            'micronaut.http.services.retrying.retry.enabled'     : true,
            'micronaut.http.services.retrying.retry.policy'      : 'fast',
            'micronaut.http.services.retrying.retry.max-attempts': 2,
        ])
        def client = clients.getBean(io.micronaut.http.client.jdk.DefaultJdkHttpClientRegistry)
            .getClient(HttpVersionSelection.forLegacyVersion(HttpVersion.HTTP_1_1), 'retrying', null)

        when:
        def body = client.toBlocking().retrieve(HttpRequest.GET("/jdk-retry/cookies/$id")
            .header(HttpHeaders.COOKIE, 'id=first'))

        then:
        // the caller's cookie and the one of the filter are sent on the first attempt and on the retried one
        body.contains('id=first') && body.contains('filter=2')
        COOKIES.get(id).size() == 2
        COOKIES.get(id).every { it.contains('id=first') && it.contains('filter=2') }
        CALLS.get(id) == 2

        cleanup:
        clients.close()
    }

    @Requires(property = 'spec.name', value = 'JdkRetryCookieSpec')
    @Controller('/jdk-retry')
    static class RetryController {
        @Get(value = '/cookies/{id}', produces = MediaType.TEXT_PLAIN)
        HttpResponse<String> cookies(String id, HttpRequest<?> request) {
            int call = CALLS.merge(id, 1, Integer::sum)
            String cookies = String.join('; ', request.headers.getAll(HttpHeaders.COOKIE))
            COOKIES.computeIfAbsent(id, { new CopyOnWriteArrayList<>() }).add(cookies)
            call == 1
                ? HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE).body('down')
                : HttpResponse.ok(cookies)
        }
    }

    @Requires(property = 'spec.name', value = 'JdkRetryCookieSpec')
    @ClientFilter('/jdk-retry/**')
    static class CookieFilter {
        @RequestFilter
        void cookie(MutableHttpRequest<?> request) {
            request.cookie(Cookie.of('filter', '2'))
        }
    }
}
