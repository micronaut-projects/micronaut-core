package io.micronaut.visitors.asynctype

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec

/**
 * The compile time check of {@code @Async} for a type that a module on the classpath of the
 * annotation processor declares to be asynchronous.
 */
class DeclaredAsyncTypeCompilationSpec extends AbstractTypeElementSpec {

    void "an @Async method can return #type"() {
        when:
        buildWorker(type, declaration)

        then:
        noExceptionThrown()

        where:
        type              | declaration
        'Task<String>'    | ''
        'Compiled'        | 'abstract class Compiled extends Task<String> { }'
        'Inherited'       | 'abstract class Inherited extends Base { } abstract class Base extends Task<String> { }'
        'Implemented'     | 'interface Implemented extends Task.Awaitable<String> { }'
        'Flux<String>'    | ''
        'Future<String>'  | 'abstract class Future<T> implements java.util.concurrent.CompletionStage<T> { }'
    }

    void "an @Async method cannot return #type"() {
        when:
        buildWorker(type, declaration)

        then:
        def e = thrown(RuntimeException)
        e.message.contains('Method must return void, a Reactive Streams type or a subtype of CompletionStage')

        where:
        type       | declaration
        'String'   | ''
        'int'      | ''
        'Task[]'   | ''
        'Compiled' | 'class Compiled implements Runnable { public void run() { } }'
    }

    private void buildWorker(String type, String declaration) {
        buildTypeElement("""
package test;

import io.micronaut.scheduling.annotation.Async;
import io.micronaut.visitors.asynctype.Task;
import reactor.core.publisher.Flux;

abstract class Worker {
    @Async
    abstract $type work();
}

$declaration
""")
    }
}
