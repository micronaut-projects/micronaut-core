package io.micronaut.http.server.netty.cors

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpMethod
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.FilterMatcher
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.HandlesMethods
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ResponseFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

class CorsHandledByFilterSpec extends Specification {

    private static final String ORIGIN = 'https://some.domain.com'

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
        'spec.name'                                                 : 'CorsHandledByFilterSpec',
        'micronaut.server.cors.enabled'                             : true,
        'micronaut.server.cors.configurations.default.allowed-origins': [ORIGIN]
    ])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "the preflight of #method #path is answered with #status"() {
        when:
        HttpResponse<?> response = preflight(path, method)

        then:
        response.status() == status
        response.header(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN) == (status == HttpStatus.OK ? ORIGIN : null)

        where:
        path              | method   || status
        '/handled/x'      | 'POST'   || HttpStatus.OK
        '/handled/x'      | 'DELETE' || HttpStatus.FORBIDDEN
        '/unhandled'      | 'POST'   || HttpStatus.FORBIDDEN
        // a filter of GET runs for a HEAD request without a route too
        '/get-only'       | 'HEAD'   || HttpStatus.OK
        // declared, but the filter does not run for it
        '/get-only'       | 'POST'   || HttpStatus.FORBIDDEN
        // only the response filter of the class matches
        '/handled-by/x'   | 'POST'   || HttpStatus.FORBIDDEN
        // the filter only runs for the routes with its annotation
        '/bound'          | 'POST'   || HttpStatus.FORBIDDEN
        '/bound'          | 'GET'    || HttpStatus.OK
        // a filter and a route of the same path
        '/handled/route'  | 'GET'    || HttpStatus.OK
        '/handled/route'  | 'POST'   || HttpStatus.OK
        '/handled/route'  | 'PUT'    || HttpStatus.FORBIDDEN
    }

    private HttpResponse<?> preflight(String path, String method) {
        try {
            return client.toBlocking().exchange(HttpRequest.OPTIONS(path)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method))
        } catch (HttpClientResponseException e) {
            return e.response
        }
    }

    @Requires(property = 'spec.name', value = 'CorsHandledByFilterSpec')
    @ServerFilter
    @HandlesMethods(HttpMethod.POST)
    static class HandlingFilter {
        @RequestFilter('/handled/**')
        HttpResponse<?> request(HttpRequest<?> request) {
            request.method == HttpMethod.OPTIONS ? null : HttpResponse.ok('handled')
        }

        @ResponseFilter('/handled-by/**')
        void response(MutableHttpResponse<?> response) {
            response.header('X-Filtered', 'true')
        }
    }

    @Requires(property = 'spec.name', value = 'CorsHandledByFilterSpec')
    @ServerFilter(value = '/get-only', methods = HttpMethod.GET)
    @HandlesMethods([HttpMethod.HEAD, HttpMethod.POST])
    static class GetFilter {
        @RequestFilter
        HttpResponse<?> request() {
            HttpResponse.ok()
        }
    }

    @Requires(property = 'spec.name', value = 'CorsHandledByFilterSpec')
    @ServerFilter('/bound')
    @Bound
    @HandlesMethods(HttpMethod.POST)
    static class BoundFilter {
        @RequestFilter
        HttpResponse<?> request() {
            HttpResponse.ok()
        }
    }

    @Requires(property = 'spec.name', value = 'CorsHandledByFilterSpec')
    @Controller
    static class RouteController {
        @Bound
        @Get('/bound')
        String bound() {
            'bound'
        }

        @Get('/handled/route')
        String route() {
            'route'
        }
    }

    @FilterMatcher
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Bound {
    }
}
