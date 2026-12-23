package io.micronaut.http.client.aop

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.annotation.RequestAttribute
import io.micronaut.http.annotation.RequestBean
import io.micronaut.http.client.annotation.Client
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class BodyUriVariableSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ['spec.name': 'BodyUriVariableSpec'])

    void "a URI variable is filled from a bean body property, other properties stay out of the query"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.update(new Cred(user: 'bob', secret: 's3cr3t'))

        then:
        result.path == '/body-uri-variable/users/bob'
        result.query == null
        result.body.contains('s3cr3t')
    }

    void "a URI variable is filled from a map body entry, other entries stay out of the query"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.updateMap([user: 'bob', secret: 's3cr3t'])

        then:
        result.path == '/body-uri-variable/users/bob'
        result.query == null
        result.body.contains('s3cr3t')
    }

    void "an unset optional query variable does not copy body entries into the query"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.things(null, [secret: 's3cr3t'])

        then:
        result.path == '/body-uri-variable/things'
        result.query == null
        result.body.contains('s3cr3t')

        when:
        result = client.things(true, [secret: 's3cr3t'])

        then:
        result.query == 'verbose=true'
    }

    void "an unset optional query variable does not copy unannotated body arguments into the query"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.thingsArgs(null, 'o')

        then:
        result.path == '/body-uri-variable/things'
        result.query == null
        result.body.contains('"other":"o"')
    }

    void "a null argument of a URI variable is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.things(null, [verbose: true])

        then:
        result.query == null

        when:
        result = client.renamed(null, [verbose: true])

        then:
        result.query == null
    }

    void "an empty argument of a URI variable is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.optionalPath('', [user: 'other'])

        then:
        result.path == '/body-uri-variable/optional'
        result.query == null
    }

    void "an argument of a URI variable wins over a body property"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.updateArgument('bob', new Cred(user: 'other', secret: 's3cr3t'))

        then:
        result.path == '/body-uri-variable/users/bob'
        result.query == null
        result.body.contains('other')
    }

    void "a null request attribute of a URI variable is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.attribute(null, [verbose: true]).query == null
        client.attribute('yes', [verbose: true]).query == 'verbose=yes'
    }

    void "a null request bean property of a URI variable is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.requestBean(new Options(), [verbose: true]).query == null
        client.requestBean(new Options(flag: false), [verbose: true]).query == 'verbose=false'
    }

    void "an argument that does not set the URI variable of its name leaves it to the body"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        def result = client.locale(Locale.GERMANY, [locale: 'fr'])

        then:
        result.query == 'locale=fr'
        result.language == 'de-DE'

        when:
        result = client.alias('hint', [locale: 'fr'])

        then:
        result.query == 'locale=fr'
    }

    @Introspected
    static class Options {
        @Nullable
        @QueryValue('verbose')
        Boolean flag
    }

    @Introspected
    static class Cred {
        String user
        String secret
    }

    @Introspected
    static class Echo {
        String path
        @Nullable
        String query
        @Nullable
        String language
        String body
    }

    @Requires(property = 'spec.name', value = 'BodyUriVariableSpec')
    @Client('/body-uri-variable')
    static interface BodyClient {
        @Put('/users/{user}')
        Echo update(@Body Cred cred)

        @Put('/users/{user}')
        Echo updateMap(@Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo things(@Nullable @QueryValue Boolean verbose, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo renamed(@Nullable @QueryValue('verbose') Boolean flag, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo attribute(@Nullable @RequestAttribute String verbose, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo requestBean(@RequestBean Options options, @Body Map<String, Object> body)

        @Post('/things{?locale}')
        Echo alias(@Bindable('locale') String hint, @Body Map<String, Object> body)

        @Post('/things{?locale}')
        Echo locale(Locale locale, @Body Map<String, Object> body)

        @Put('/users/{user}')
        Echo updateArgument(String user, @Body Cred cred)

        @Post('/optional{/user}')
        Echo optionalPath(@PathVariable String user, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo thingsArgs(@Nullable String verbose, String other)
    }

    @Requires(property = 'spec.name', value = 'BodyUriVariableSpec')
    @Controller('/body-uri-variable')
    static class EchoController {
        @Put('/users/{user}')
        Echo update(String user, HttpRequest<?> request, @Body String body) {
            echo(request, body)
        }

        @Post('/things')
        Echo things(HttpRequest<?> request, @Body String body) {
            echo(request, body)
        }

        @Post('/optional{/user}')
        Echo optional(@Nullable String user, HttpRequest<?> request, @Body String body) {
            echo(request, body)
        }

        private static Echo echo(HttpRequest<?> request, String body) {
            new Echo(path: request.uri.rawPath, query: request.uri.rawQuery, language: request.headers.get('Accept-Language'), body: body)
        }
    }
}
