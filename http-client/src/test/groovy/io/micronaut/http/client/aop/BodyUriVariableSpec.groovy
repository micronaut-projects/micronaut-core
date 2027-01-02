package io.micronaut.http.client.aop

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.async.annotation.SingleResult
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.http.HttpRequest
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.Put
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.annotation.RequestAttribute
import io.micronaut.http.annotation.RequestBean
import io.micronaut.http.client.annotation.Client
import io.micronaut.runtime.server.EmbeddedServer
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.lang.annotation.ElementType
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.annotation.Target
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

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

    void "a null or empty argument of a required path variable is an error if the body has a value for it"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        client.updateRequired(user, [user: 'bob'])

        then:
        def e = thrown(IllegalArgumentException)
        e.message.contains('[user]')
        !e.message.contains('bob')

        when:
        client.updateRequiredAsync(user, [user: 'bob']).get()

        then:
        e = thrown(ExecutionException)
        e.cause instanceof IllegalArgumentException

        when:
        Mono.from(client.updateRequiredReactive(user, [user: 'bob'])).block()

        then:
        thrown(IllegalArgumentException)

        where:
        user << [null, '']
    }

    void "an empty argument without annotation is an error if the body has a value for its path variable"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        client.updateArgument('', new Cred(user: 'bob', secret: 's3cr3t'))

        then:
        thrown(IllegalArgumentException)
    }

    void "an empty path variable is sent if the body has no value for it"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.itemText('', 'text').path == '/body-uri-variable/items/'
        client.itemMap('', [other: 'x']).path == '/body-uri-variable/items/'
    }

    void "a variable that is required in one place of the template is an error"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        when:
        client.updateMixed(null, [user: 'bob'])

        then:
        thrown(IllegalArgumentException)
    }

    void "a null property of a nested request bean is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.nestedRequestBean(new Outer(options: new Options()), [verbose: true]).query == null
        client.nestedRequestBean(new Outer(options: new Options(flag: false)), [verbose: true]).query == 'verbose=false'
    }

    void "a null argument without annotation is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.unannotated(null, [verbose: true]).query == null
    }

    void "a null argument with a composed annotation is not replaced by a body entry"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.composed(null, [verbose: true]).query == null
        client.composed(false, [verbose: true]).query == 'verbose=false'
    }

    void "a method without a body still sends the body properties in the query"() {
        given:
        def client = embeddedServer.applicationContext.getBean(BodyClient)

        expect:
        client.search(null, 5).query == 'age=5'
        client.searchBean(null, new Cred(user: 'bob', secret: 's')).query.split('&').toList().toSet() == ['user=bob', 'secret=s'].toSet()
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
    static class Outer {
        @Nullable
        @NestedBean
        Options options
        @Nullable
        @NestedBean
        Outer outer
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

        @Put('/users/{user}')
        Echo updateRequired(@Nullable @PathVariable String user, @Body Map<String, Object> body)

        @Put('/users/{user}{?user}')
        Echo updateMixed(@Nullable @PathVariable String user, @Body Map<String, Object> body)

        @Post('/items/{item}')
        Echo itemText(String item, @Body String text)

        @Post('/items/{item}')
        Echo itemMap(String item, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo nestedRequestBean(@RequestBean Outer outer, @Body Map<String, Object> body)

        @Put('/users/{user}')
        CompletableFuture<Echo> updateRequiredAsync(@Nullable @PathVariable String user, @Body Map<String, Object> body)

        @Put('/users/{user}')
        @SingleResult
        Publisher<Echo> updateRequiredReactive(@Nullable @PathVariable String user, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo unannotated(@Nullable String verbose, @Body Map<String, Object> body)

        @Post('/things{?verbose}')
        Echo composed(@Nullable @Verbose Boolean flag, @Body Map<String, Object> body)

        @Get('/things{?name}')
        Echo search(@Nullable String name, Integer age)

        @Get('/things{?name}')
        Echo searchBean(@Nullable String name, @Body Cred cred)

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

        @Get('/things')
        Echo search(HttpRequest<?> request) {
            echo(request, '')
        }

        @Post('/things')
        Echo things(HttpRequest<?> request, @Body String body) {
            echo(request, body)
        }

        @Post('/items/')
        Echo item(HttpRequest<?> request, @Body String body) {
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

@QueryValue('verbose')
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
@interface Verbose {
}

@RequestBean
@Retention(RetentionPolicy.RUNTIME)
@Target([ElementType.FIELD, ElementType.PARAMETER])
@interface NestedBean {
}
