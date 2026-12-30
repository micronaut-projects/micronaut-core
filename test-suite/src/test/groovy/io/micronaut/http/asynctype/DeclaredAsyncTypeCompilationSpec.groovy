package io.micronaut.http.asynctype

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext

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
