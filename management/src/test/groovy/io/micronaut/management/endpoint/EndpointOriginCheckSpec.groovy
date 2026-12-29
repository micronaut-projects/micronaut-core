package io.micronaut.management.endpoint

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * The management endpoints are marked with {@link io.micronaut.http.annotation.SameOrigin}: the CORS filter accepts a
 * request to them only from their own origin by default.
 */
class EndpointOriginCheckSpec extends Specification {

    @AutoCleanup
    EmbeddedServer server

    @AutoCleanup
    HttpClient client

    private void start(Map<String, Object> config = [:]) {
        server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'EndpointOriginCheckSpec', 'endpoints.refresh.sensitive': false] + config)
        client = server.applicationContext.createBean(HttpClient, server.URL)
    }

    private int status(HttpRequest<?> request) {
        try {
            return client.toBlocking().exchange(request).status().code
        } catch (HttpClientResponseException e) {
            return e.status.code
        }
    }

    private static HttpRequest<?> refresh() {
        return HttpRequest.POST('/refresh', '{}').contentType(MediaType.APPLICATION_JSON_TYPE)
    }

    void "a request to an endpoint without an origin is accepted"() {
        given:
        start()

        expect:
        status(HttpRequest.GET('/health')) == 200
        status(refresh()) == 200
    }

    void "a request to an endpoint from its own origin is accepted"() {
        given:
        start()

        expect:
        status(refresh().header('Origin', "http://localhost:${server.port}")) == 200
        status(refresh().header('Host', 'example.com').header('Origin', 'https://example.com')) == 200
        status(refresh().header('Host', 'example.com:8443').header('Origin', 'https://example.com:8443')) == 200
    }

    void "a request to an endpoint from another origin is refused, also on a host that is not local"() {
        given:
        start()

        expect:
        status(refresh().header('Origin', origin)) == 403
        status(HttpRequest.GET('/health').header('Origin', origin)) == 403
        status(HttpRequest.HEAD('/health').header('Origin', origin)) == 403
        status(refresh().header('Host', 'example.com').header('Origin', origin)) == 403

        where:
        origin << ['https://evil.example', 'null', 'http://localhost:1']
    }

    void "localhost pass-through does not turn the check of the endpoints off"() {
        given:
        start(['micronaut.server.cors.localhost-pass-through': true])

        expect:
        status(refresh().header('Origin', 'http://localhost:1')) == 403
    }

    void "a forwarded host is read only when the host resolution enables it"() {
        when:
        start()

        then:
        status(refresh().header('Host', 'example.com').header('X-Forwarded-Host', 'evil.example').header('Origin', 'https://evil.example')) == 403

        when:
        server.close()
        client.close()
        start(['micronaut.server.host-resolution.allow-xforwarded': true])

        then:
        status(refresh().header('Host', 'internal:8080').header('X-Forwarded-Host', 'app.example.com')
            .header('Origin', 'https://app.example.com')) == 200
    }

    void "an origin a CORS configuration allows by name is accepted, any origin is not"() {
        when:
        start(['micronaut.server.cors.enabled': true,
               'micronaut.server.cors.configurations.dashboard.allowed-origins': ['https://dashboard.example.com']])

        then:
        status(refresh().header('Host', 'example.com').header('Origin', 'https://dashboard.example.com')) == 200
        status(refresh().header('Host', 'example.com').header('Origin', 'https://evil.example')) == 403

        when:
        server.close()
        client.close()
        start(['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.any.allowed-origins': '*'])

        then:
        status(refresh().header('Host', 'example.com').header('Origin', 'https://evil.example')) == 403
    }

    void "the browser's Sec-Fetch-Site overrules a host match that compares no schemes"() {
        given:
        start()

        expect:
        status(refresh().header('Host', 'example.com').header('Origin', 'https://example.com').header('Sec-Fetch-Site', 'same-origin')) == 200
        status(refresh().header('Host', 'example.com').header('Origin', 'http://example.com').header('Sec-Fetch-Site', 'same-site')) == 403
        status(refresh().header('Host', 'example.com').header('Origin', 'http://example.com').header('Sec-Fetch-Site', 'cross-site')) == 403
    }

    void "an origin allowed by name is accepted only for the methods its configuration allows"() {
        given: 'a configuration of any origin, and one that names the origin for GET only'
        start(['micronaut.server.cors.enabled': true,
               'micronaut.server.cors.configurations.any.allowed-origins': ['*'],
               'micronaut.server.cors.configurations.partner.allowed-origins': ['https://partner.example.com'],
               'micronaut.server.cors.configurations.partner.allowed-methods': ['GET']])

        expect:
        status(HttpRequest.GET('/health').header('Host', 'example.com').header('Origin', 'https://partner.example.com')) == 200
        status(refresh().header('Host', 'example.com').header('Origin', 'https://partner.example.com')) == 403
    }

    void "a configuration that names the origin decides the preflight and the response headers, not one of any origin"() {
        given:
        start(['micronaut.server.cors.enabled': true,
               'micronaut.server.cors.configurations.any.allowed-origins': ['*'],
               'micronaut.server.cors.configurations.any.allow-credentials': true,
               'micronaut.server.cors.configurations.partner.allowed-origins': ['https://partner.example.com'],
               'micronaut.server.cors.configurations.partner.allowed-methods': ['GET'],
               'micronaut.server.cors.configurations.partner.allow-credentials': false])

        when:
        HttpResponse<?> response = client.toBlocking().exchange(HttpRequest.GET('/health').header('Host', 'example.com')
            .header('Origin', 'https://partner.example.com'))

        then:
        response.headers.get('Access-Control-Allow-Origin') == 'https://partner.example.com'
        !response.headers.contains('Access-Control-Allow-Credentials')

        expect:
        status(HttpRequest.OPTIONS('/refresh').header('Host', 'example.com').header('Origin', 'https://partner.example.com')
            .header('Access-Control-Request-Method', 'POST')) == 403
    }

    void "with the origin check off, a same-origin request with the opaque origin meets the drive-by localhost protection as before"() {
        given:
        start(['micronaut.server.cors.origin-check': 'none'])

        expect:
        status(refresh().header('Origin', 'null').header('Sec-Fetch-Site', 'same-origin')) == 403
    }

    void "a same-origin request with the opaque origin still follows the methods of a CORS configuration"() {
        given:
        start(['micronaut.server.cors.enabled': true,
               'micronaut.server.cors.configurations.web.allowed-origins': '*',
               'micronaut.server.cors.configurations.web.allowed-methods': ['GET']])

        expect:
        status(HttpRequest.GET('/health').header('Origin', 'null').header('Sec-Fetch-Site', 'same-origin')) == 200
        status(refresh().header('Origin', 'null').header('Sec-Fetch-Site', 'same-origin')) == 403
    }

    void "the origin check can be turned off"() {
        given:
        start(['micronaut.server.cors.origin-check': 'none'])

        expect:
        status(refresh().header('Host', 'example.com').header('Origin', 'https://evil.example')) == 200
    }

    void "the origin is checked when a sensitivity handler handles the sensitivity"() {
        given:
        start(['spec.handler': true, 'endpoints.refresh.sensitive': true])

        expect: 'a host that is not local, so that the drive-by localhost protection stays out of the way'
        status(refresh().header('Host', 'example.com').header('Origin', 'https://evil.example')) == 403
        status(refresh()) == 200
    }

    void "a page of another origin cannot name its own host with a forwarded header"() {
        given: 'any origin, and a host resolution that reads X-Forwarded-Host'
        start(['micronaut.server.cors.enabled': true, 'micronaut.server.cors.configurations.any.allowed-origins': '*',
               'micronaut.server.host-resolution.allow-xforwarded': true])

        expect: 'the preflight that would let the page send the header is refused'
        status(HttpRequest.OPTIONS('/refresh').header('Host', 'example.com').header('Origin', 'https://evil.example')
            .header('Access-Control-Request-Method', 'POST')
            .header('Access-Control-Request-Headers', 'content-type,x-forwarded-host')) == 403

        and: 'the proxy that sets the header still serves the pages of its own host'
        status(refresh().header('Host', 'internal:8080').header('X-Forwarded-Host', 'app.example.com')
            .header('Origin', 'https://app.example.com')) == 200
    }

    void "every endpoint route is marked same-origin by the endpoint annotation"() {
        given:
        start()
        def routes = server.applicationContext.getBean(io.micronaut.web.router.Router).uriRoutes()
            .filter { it.uriMatchTemplate.toPathString() in ['/refresh', '/health'] }
            .toList()

        expect: 'the GET and implicit HEAD of /health and the POST of /refresh'
        routes.size() >= 3
        routes.every { it.annotationMetadata.hasStereotype(io.micronaut.http.annotation.SameOrigin) }
    }

    void "the origin check answers with no-store"() {
        given:
        start()

        when:
        client.toBlocking().exchange(refresh().header('Host', 'example.com').header('Origin', 'https://evil.example'))

        then:
        HttpClientResponseException e = thrown()
        e.status.code == 403
        e.response.headers.get('Cache-Control') == 'no-store'
    }

    void "a route of the application on a host that is not local is not checked by default"() {
        given:
        start()

        expect:
        status(HttpRequest.POST('/origin-check-app', '').header('Host', 'example.com').header('Origin', 'https://evil.example')) == 200
    }

    @Requires(property = 'spec.name', value = 'EndpointOriginCheckSpec')
    @Controller('/origin-check-app')
    static class AppController {
        @Post
        HttpResponse<?> post() {
            return HttpResponse.ok()
        }
    }

    @Requires(property = 'spec.handler', value = 'true')
    @Singleton
    static class Handler implements EndpointSensitivityHandler {
    }
}
