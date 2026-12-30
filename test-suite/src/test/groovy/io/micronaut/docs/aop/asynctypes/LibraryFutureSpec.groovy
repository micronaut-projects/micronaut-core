package io.micronaut.docs.aop.asynctypes

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.type.Argument
import io.micronaut.function.FunctionBean
import io.micronaut.function.client.FunctionClient
import io.micronaut.function.client.FunctionDefinition
import io.micronaut.function.client.http.HttpFunctionExecutor
import io.micronaut.http.annotation.Body
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Named

import java.util.concurrent.TimeUnit
import java.util.function.Function

/**
 * The asynchronous type of the guide.
 */
class LibraryFutureSpec extends AbstractTypeElementSpec {

    void "an @Async method that returns the type runs on the executor"() {
        given:
        ApplicationContext context = buildContext('test.ReportService', '''
package test;

import io.micronaut.docs.aop.asynctypes.LibraryFuture;
import io.micronaut.scheduling.annotation.Async;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

@Singleton
class ReportService {

    @Async
    LibraryFuture<String> create() {
        String report = "Report by " + Thread.currentThread().getName();
        return LibraryFuture.fromStage(CompletableFuture.completedFuture(report));
    }
}
''', true)

        when:
        String report = value(getBean(context, 'test.ReportService').create())

        then:
        report.startsWith('Report by ')
        report != 'Report by ' + Thread.currentThread().name

        cleanup:
        context?.close()
    }

    void "a function client returns the type"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'LibraryFutureSpec'])
        ApplicationContext context = server.applicationContext
        HttpClient client = context.createBean(HttpClient, server.URL)
        def definition = Stub(FunctionDefinition) {
            getName() >> 'library/shout'
            getURI() >> Optional.of(URI.create("$server.URL/library/shout"))
        }

        expect:
        value(context.getBean(LibraryFunctionClient).shout('hi')) == 'HI'

        and: 'the executor too, when it is called for the type'
        value(new HttpFunctionExecutor<String, LibraryFuture<String>>(context.conversionService, client)
            .invoke(definition, 'hi', Argument.of(LibraryFuture, String))) == 'HI'

        cleanup:
        client?.close()
        server?.close()
    }

    private static <T> T value(LibraryFuture<T> future) {
        future.toStage().toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    @Requires(property = 'spec.name', value = 'LibraryFutureSpec')
    @FunctionClient
    static interface LibraryFunctionClient {
        @Named('library/shout')
        LibraryFuture<String> shout(String text)
    }

    @Requires(property = 'spec.name', value = 'LibraryFutureSpec')
    @FunctionBean('library/shout')
    static class ShoutFunction implements Function<String, String> {
        @Override
        String apply(@Body String text) {
            text.toUpperCase()
        }
    }
}
