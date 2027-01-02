package io.micronaut.management.endpoint

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.io.socket.SocketUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Filter
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.server.netty.NettyEmbeddedServer
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.web.router.RouteAttributes
import org.jspecify.annotations.Nullable
import spock.lang.Issue
import spock.lang.Retry
import spock.lang.Specification


class EndpointsPortSpec extends Specification {
    // retry as a port binding conflict on CI can occur
    @Retry
    def "test that it is possible to change admin port"() {
        given:
        def port = SocketUtils.findAvailableTcpPort()
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': getClass().simpleName,
                'micronaut.application.name': 'foo',
                'endpoints.all.port': port,
                'endpoints.all.enabled': true
        ])
        HttpClient rxClient = server.applicationContext.createBean(HttpClient.class, new URL("http://localhost:$port"))
        HttpClient serverClient = server.applicationContext.createBean(HttpClient.class, server.getURL())

        when:
        rxClient.toBlocking().retrieve('/health')

        then:
        noExceptionThrown()

        when:
        serverClient.toBlocking().retrieve('/health')

        then:
        def e = thrown(HttpClientResponseException)

        when:
        def response = e.response

        then:
        response.status == HttpStatus.NOT_FOUND

        cleanup:
        serverClient.close()
        rxClient.close()
        server.close()
    }

    // retry as a port binding conflict on CI can occur
    @Retry
    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/3839")
    def "test admin port can be configured to be the same as the server port"() {
        given:
        def port = SocketUtils.findAvailableTcpPort()
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': getClass().simpleName,
                'micronaut.application.name': 'foo',
                'micronaut.server.port': port,
                'endpoints.all.port': port,
                'endpoints.all.enabled': true
        ])
        HttpClient serverClient = server.applicationContext.createBean(HttpClient.class, server.getURL())

        when:
        serverClient.toBlocking().retrieve('/health')

        then:
        noExceptionThrown()

        cleanup:
        serverClient.close()
        server.close()
    }

    @Retry
    void "test normal routes do not respond to the management port"() {
        def port = SocketUtils.findAvailableTcpPort()
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': getClass().simpleName,
                'endpoints.all.port': port,
                'endpoints.all.enabled': true
        ])
        HttpClient managementClient = server.applicationContext.createBean(HttpClient.class, new URL("http://localhost:$port"))
        HttpClient serverClient = server.applicationContext.createBean(HttpClient.class, server.getURL())

        when:
        serverClient.toBlocking().retrieve('/normal-route')

        then:
        noExceptionThrown()

        when:
        managementClient.toBlocking().retrieve('/normal-route')

        then:
        def e = thrown(HttpClientResponseException)

        when:
        def response = e.response

        then:
        response.status == HttpStatus.NOT_FOUND

        cleanup:
        serverClient.close()
        managementClient.close()
        server.close()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/9822")
    void "test endpoints are exposed on the random management port #port only"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
                'spec.name': getClass().simpleName,
                'micronaut.server.port': -1,
                'endpoints.all.port': port,
                'endpoints.health.enabled': true,
                'endpoints.health.sensitive': false,
                'endpoints.beans.enabled': true,
                'endpoints.beans.sensitive': true,
                'reject-unmatched': rejectUnmatched
        ])
        Collection<Integer> managementPorts = (server as NettyEmbeddedServer).boundPorts - server.port

        expect:
        managementPorts.size() == 1
        status(managementPorts.first(), '/health') == 200
        status(managementPorts.first(), '/beans') == 401
        status(managementPorts.first(), '/normal-route') == unmatched
        status(server.port, '/health') == unmatched
        status(server.port, '/normal-route') == 200

        cleanup:
        server.close()

        where:
        port | rejectUnmatched | unmatched
        -1   | false           | 404
        0    | false           | 404
        -1   | true            | 401
        0    | true            | 401
    }

    private static int status(int port, String path) {
        HttpURLConnection connection = (HttpURLConnection) new URL("http://localhost:$port$path").openConnection()
        try {
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Like Micronaut Security, rejects a request that no route matches with a 401.
     */
    @Requires(property = 'spec.name', value = 'EndpointsPortSpec')
    @Requires(property = 'reject-unmatched', value = 'true')
    @ServerFilter(Filter.MATCH_ALL_PATTERN)
    static class RejectUnmatchedFilter {

        @RequestFilter
        @Nullable
        HttpResponse<?> filter(HttpRequest<?> request) {
            return RouteAttributes.getRouteMatch(request).isPresent() ? null : HttpResponse.unauthorized()
        }
    }

    @Controller("/normal-route")
    static class NormalRoute {

        @Get
        String notFound() {
            "ok"
        }
    }
}
