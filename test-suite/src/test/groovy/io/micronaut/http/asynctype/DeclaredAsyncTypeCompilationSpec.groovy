package io.micronaut.http.asynctype

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext

import java.util.concurrent.TimeUnit

/**
 * The compile time check of {@code @Async} for a type that a module on the classpath of the
 * annotation processor declares to be asynchronous.
 */
class DeclaredAsyncTypeCompilationSpec extends AbstractTypeElementSpec {

    void "an @Async method that returns the type runs on the executor"() {
        given:
        ApplicationContext context = buildContext('test.Worker', '''
package test;

import io.micronaut.http.asynctype.Deferred;
import io.micronaut.scheduling.annotation.Async;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

@Singleton
class Worker {
    @Async
    Deferred<Thread> thread() {
        return Deferred.of(CompletableFuture.completedFuture(Thread.currentThread()));
    }
}
''', true)

        when:
        Deferred<Thread> thread = getBean(context, 'test.Worker').thread()

        then:
        thread.join() != Thread.currentThread()

        cleanup:
        context?.close()
    }

    void "an @Async method that returns the type of the guide runs on the executor"() {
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
        String report = getBean(context, 'test.ReportService').create().toStage().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        report.startsWith('Report by ')
        report != 'Report by ' + Thread.currentThread().name

        cleanup:
        context?.close()
    }

    void "an @Async method can return a type that is compiled with it and #relation the declared one"() {
        when:
        buildTypeElement("""
package test;

import io.micronaut.http.asynctype.Deferred;
import io.micronaut.scheduling.annotation.Async;
import java.util.concurrent.CompletableFuture;

abstract class Worker {
    @Async
    abstract Task<String> name();
}

$declaration
""")

        then:
        noExceptionThrown()

        where:
        relation     | declaration
        'extends'    | 'abstract class Task<T> extends Deferred<T> { Task() { super(new CompletableFuture<T>()); } }'
        'inherits'   | 'abstract class Task<T> extends Base<T> { } abstract class Base<T> extends Deferred<T> { Base() { super(new CompletableFuture<T>()); } }'
        'implements' | 'interface Task<T> extends Deferred.Awaitable<T> { }'
    }

    void "an @Async method that returns another type is refused"() {
        when:
        buildTypeElement('''
package test;

import io.micronaut.scheduling.annotation.Async;

class Worker {
    @Async
    String name() {
        return "";
    }
}
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('Method must return void, a Reactive Streams type or a subtype of CompletionStage')
    }
}
