package io.micronaut.inject.lifecycle

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * startAsync and stopAsync start and stop a context without blocking the caller while lifecycle methods of its beans
 * complete asynchronously.
 */
class AsyncContextLifecycleSpec extends AbstractTypeElementSpec {

    private static final String EVENTS = '''
class Events {
    static final java.util.List<String> LOG = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    static final java.util.concurrent.CompletableFuture<Void> GATE = new java.util.concurrent.CompletableFuture<>();
}
'''

    private ApplicationContextBuilder lastBuilder

    @Override
    protected void configureContext(ApplicationContextBuilder contextBuilder) {
        super.configureContext(contextBuilder)
        lastBuilder = contextBuilder
    }

    void 'startAsync completes once the async @PostConstruct of an eager bean completed, without blocking the caller'() {
        given: "a context of the compiled beans, in which the eager bean is enabled"
        ApplicationContext compiled = buildContext("""
package asynccontext.start;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PostConstruct;
import java.util.concurrent.CompletionStage;

$EVENTS

@Context
@Requires(property = "eager.enabled")
class Eager {
    @PostConstruct
    CompletionStage<Void> init() {
        Events.LOG.add("init started");
        return Events.GATE.thenRun(() -> Events.LOG.add("init completed"));
    }
}
""")
        ApplicationContext context = lastBuilder.properties('eager.enabled': true).build()

        when:
        gate(compiled, 'asynccontext.start')
        CompletionStage<?> stage = context.startAsync()
        waitFor { log(compiled, 'asynccontext.start') == ['init started'] }

        then:
        !stage.toCompletableFuture().isDone()

        when:
        gate(compiled, 'asynccontext.start').complete(null)

        then:
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS).is(context)
        context.isRunning()
        log(compiled, 'asynccontext.start') == ['init started', 'init completed']

        cleanup:
        context?.close()
        compiled.close()
    }

    void 'the failure of an async @PostConstruct of an eager bean fails the stage startAsync returned'() {
        given:
        ApplicationContext compiled = buildContext("""
package asynccontext.startfailure;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PostConstruct;
import java.util.concurrent.CompletionStage;

$EVENTS

@Context
@Requires(property = "eager.enabled")
class Eager {
    @PostConstruct
    CompletionStage<Void> init() {
        return Events.GATE;
    }
}
""")
        ApplicationContext context = lastBuilder.properties('eager.enabled': true).build()

        when:
        gate(compiled, 'asynccontext.startfailure')
        CompletionStage<?> stage = context.startAsync()
        gate(compiled, 'asynccontext.startfailure').completeExceptionally(new IllegalStateException("init failed"))
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it.message == 'init failed' }

        cleanup:
        context?.close()
        compiled.close()
    }

    void 'stopAsync completes once the async @PreDestroy methods completed, without blocking the caller'() {
        given:
        ApplicationContext context = buildContext("""
package asynccontext.stop;

import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PreDestroy
    CompletionStage<Void> destroy() {
        Events.LOG.add("destroy started");
        return Events.GATE.thenRun(() -> Events.LOG.add("destroyed"));
    }
}
""")
        context.getBean(context.classLoader.loadClass('asynccontext.stop.Service'))
        List<String> log = context.classLoader.loadClass('asynccontext.stop.Events').LOG
        CompletableFuture<Void> stopGate = gate(context, 'asynccontext.stop')

        when:
        CompletionStage<?> stage = context.stopAsync()
        waitFor { log == ['destroy started'] }

        then:
        !stage.toCompletableFuture().isDone()

        when:
        stopGate.complete(null)

        then:
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS).is(context)
        !context.isRunning()
        log == ['destroy started', 'destroyed']
    }

    private static List<String> log(ApplicationContext context, String pkg) {
        new ArrayList<>(context.classLoader.loadClass(pkg + '.Events').LOG as List<String>)
    }

    /**
     * The gate the async lifecycle methods of a spec wait for. It opens by itself after a while, so that a call that
     * blocks its caller until the gate opens fails the spec, rather than hangs it.
     */
    private static CompletableFuture<Void> gate(ApplicationContext context, String pkg) {
        (context.classLoader.loadClass(pkg + '.Events').GATE as CompletableFuture<Void>).completeOnTimeout(null, 10, TimeUnit.SECONDS)
    }

    private static void waitFor(Closure<Boolean> condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition.call()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("condition not met in time")
            }
            Thread.sleep(10)
        }
    }

    private static List<Throwable> causes(Throwable e) {
        List<Throwable> all = []
        while (e != null) {
            all << e
            e = e.cause
        }
        all
    }
}
