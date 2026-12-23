package io.micronaut.http.server.netty

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class MutableRequestUriBuilderSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            'spec.name': 'MutableRequestUriBuilderSpec',
            'micronaut.server.max-params': 3,
    ])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "a rebuilt URI has the parameters of the request for #query"() {
        expect:
        client.toBlocking().retrieve("/rebuild?$query") == expected

        where:
        query                 | expected
        'a=1&b=2&a=3'         | '/other?a=1&a=3&b=2&x=y'
        'a=1&b=2&b=3&a=4'     | '/other?a=1&b=2&b=3&x=y'
        'a=1&b=2&c=3&d=4'     | '/other?a=1&b=2&c=3&x=y'
        'a=%20%26&b='         | '/other?a=+%26&b=&x=y'
        'a=%7Bb%7D'           | '/other?a=%7Bb%7D&x=y'
    }

    void "a URI without a query is rebuilt"() {
        expect:
        client.toBlocking().retrieve("/rebuild") == '/other?x=y'
    }

    @Requires(property = 'spec.name', value = 'MutableRequestUriBuilderSpec')
    @Controller
    static class RebuildController {
        @Get('/rebuild')
        String rebuild(HttpRequest<?> request) {
            MutableHttpRequest<?> mutable = request.mutate()
            return mutable.uri { it.replacePath('/other').queryParam('x', 'y') }.uri.toString()
        }
    }
}
