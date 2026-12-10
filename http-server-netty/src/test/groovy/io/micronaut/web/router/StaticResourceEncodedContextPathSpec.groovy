package io.micronaut.web.router

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.web.router.resource.StaticResourceResolver
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

class StaticResourceEncodedContextPathSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            'micronaut.server.context-path': '/intranet',
            'micronaut.router.static-resources.public.paths': 'classpath:public',
            'micronaut.router.static-resources.public.mapping': '/**',
            'micronaut.router.static-resources.foo.paths': 'classpath:public/foo',
            'micronaut.router.static-resources.foo.mapping': '/docs/**',
    ])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    @Unroll
    void "the static resource of #path is served as the router routes the raw path: #expected"() {
        expect:
        status(path) == expected

        where:
        path                         | expected
        '/intranet/index.html'       | 200
        '/intranet/'                 | 200
        '/intranet/%69ndex.html'     | 404
        '/%69ntranet/index.html'     | 404
        '/%69ntranet/'               | 404
        '/%2Fintranet/index.html'    | 404
        '/intranet/docs/index.html'  | 200
        '/intranet/doc%73/index.html' | 404
    }

    void "the resolver resolves a request path whose raw form spells the literal part of a mapping"() {
        given:
        StaticResourceResolver resolver = server.applicationContext.getBean(StaticResourceResolver)

        expect:
        resolver.resolveRequest('/intranet/index.html', '/intranet/index.html').isPresent()
        resolver.resolveRequest('/intranet', '/intranet').isPresent()
        !resolver.resolveRequest('/intranet/%69ndex.html', '/intranet/index.html').isPresent()
        !resolver.resolveRequest('/%69ntranet/index.html', '/intranet/index.html').isPresent()
        !resolver.resolveRequest('/%69ntranet', '/intranet').isPresent()
        // the decoded path alone still resolves, as before
        resolver.resolve('/intranet/index.html').isPresent()
    }

    private int status(String path) {
        try {
            return client.toBlocking().exchange(HttpRequest.GET(URI.create(path)), String).code()
        } catch (HttpClientResponseException e) {
            return e.status.code
        }
    }
}
