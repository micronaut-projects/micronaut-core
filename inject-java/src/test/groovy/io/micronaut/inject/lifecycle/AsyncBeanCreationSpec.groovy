package io.micronaut.inject.lifecycle

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanContext
import io.micronaut.context.BeanResolutionContext
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.ThreadPropagatedContextElement
import io.micronaut.inject.qualifiers.Qualifiers

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * getBeanAsync and findBeanAsync create a bean without blocking the caller while lifecycle methods of the bean, or of
 * the beans it depends on, complete asynchronously; the bean they complete with is the one a synchronous lookup returns.
 */
class AsyncBeanCreationSpec extends AbstractTypeElementSpec {

    private static final String EVENTS = '''
class Events {
    static final java.util.List<String> LOG = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    static final java.util.concurrent.CompletableFuture<Void> GATE = new java.util.concurrent.CompletableFuture<>();
}
'''

    void 'getBeanAsync completes once the async @PostConstruct of the bean completed, without blocking the caller'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.simple;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    CompletionStage<Void> init() {
        Events.LOG.add("init started");
        return Events.GATE.thenRun(() -> Events.LOG.add("init completed"));
    }
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.simple.Service')

        when: "the lookup returns while the callback is still pending"
        gate(context, 'asynccreation.simple')
        CompletionStage<?> stage = context.getBeanAsync(type)
        waitFor { log(context, 'asynccreation.simple') == ['init started'] }

        then:
        !stage.toCompletableFuture().isDone()

        when:
        gate(context, 'asynccreation.simple').complete(null)
        Object bean = stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then: "it completes with the singleton a synchronous lookup returns"
        log(context, 'asynccreation.simple') == ['init started', 'init completed']
        bean.is(context.getBean(type))

        cleanup:
        context.close()
    }

    void 'getBeanAsync does not block while a dependency of the bean completes its @PostConstruct'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.dependency;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Connection {
    @PostConstruct
    CompletionStage<Void> connect() {
        return Events.GATE.thenRun(() -> Events.LOG.add("connected"));
    }
}

@Singleton
class Repository {
    final Connection connection;

    Repository(Connection connection) {
        Events.LOG.add("repository created");
        this.connection = connection;
    }
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.dependency.Repository')

        when:
        gate(context, 'asynccreation.dependency')
        CompletionStage<?> stage = context.getBeanAsync(type)

        then:
        !stage.toCompletableFuture().isDone()
        log(context, 'asynccreation.dependency').isEmpty()

        when:
        gate(context, 'asynccreation.dependency').complete(null)
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then: "the bean is created once its dependency is initialized"
        log(context, 'asynccreation.dependency') == ['connected', 'repository created']

        cleanup:
        context.close()
    }

    void 'a synchronous lookup of a singleton whose async creation is pending waits for it and returns the same bean'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.concurrent;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    Service() {
        Events.LOG.add("created");
    }

    @PostConstruct
    CompletionStage<Void> init() {
        return Events.GATE;
    }
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.concurrent.Service')
        gate(context, 'asynccreation.concurrent')
        CompletionStage<?> stage = context.getBeanAsync(type)
        waitFor { log(context, 'asynccreation.concurrent') == ['created'] }

        when:
        CompletableFuture<Object> lookup = CompletableFuture.supplyAsync { context.getBean(type) }
        Thread.sleep(100)

        then:
        !lookup.isDone()

        when:
        gate(context, 'asynccreation.concurrent').complete(null)

        then:
        lookup.get(10, TimeUnit.SECONDS).is(stage.toCompletableFuture().get(10, TimeUnit.SECONDS))
        log(context, 'asynccreation.concurrent') == ['created']

        cleanup:
        context.close()
    }

    void 'BeanCreatedEventListeners see the bean once its async @PostConstruct completed, as with getBean'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.listener;

import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    CompletionStage<Void> init() {
        return Events.GATE.thenRun(() -> Events.LOG.add("init completed"));
    }
}

@Singleton
class ServiceListener implements BeanCreatedEventListener<Service> {
    @Override
    public Service onCreated(BeanCreatedEvent<Service> event) {
        Events.LOG.add("listener");
        return event.getBean();
    }
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.listener.Service')

        when:
        gate(context, 'asynccreation.listener')
        CompletionStage<?> stage = context.getBeanAsync(type)
        gate(context, 'asynccreation.listener').complete(null)
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        log(context, 'asynccreation.listener') == ['init completed', 'listener']

        cleanup:
        context.close()
    }

    void 'the failure of an async @PostConstruct fails the stage getBeanAsync returned'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.failure;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    CompletionStage<Void> init() {
        return Events.GATE;
    }
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.failure.Service')

        when:
        gate(context, 'asynccreation.failure')
        CompletionStage<?> stage = context.getBeanAsync(type)
        gate(context, 'asynccreation.failure').completeExceptionally(new IllegalStateException("init failed"))
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        causes(e).any { it.message == 'init failed' }

        cleanup:
        context.close()
    }

    void 'getBeanAsync of a missing bean fails with NoSuchBeanException and findBeanAsync completes empty'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.missing;

import jakarta.inject.Singleton;

$EVENTS

interface Missing {
}

@Singleton
class Present {
}
""")
        Class<?> missing = context.classLoader.loadClass('asynccreation.missing.Missing')
        Class<?> present = context.classLoader.loadClass('asynccreation.missing.Present')

        when:
        context.getBeanAsync(missing).toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof NoSuchBeanException

        expect:
        !context.findBeanAsync(missing).toCompletableFuture().get(10, TimeUnit.SECONDS).isPresent()
        context.findBeanAsync(present).toCompletableFuture().get(10, TimeUnit.SECONDS).get().is(context.getBean(present))

        cleanup:
        context.close()
    }

    void 'a lookup of a singleton already created completes at once, with the bean a synchronous lookup returns'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.created;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

$EVENTS

interface Service {
}

@Singleton
@Named("first")
class FirstService implements Service {
}

@Singleton
@Named("second")
class SecondService implements Service {
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.created.Service')
        def second = Qualifiers.byName('second')
        Object bean = context.getBean(type, second)

        expect: "the stages are complete when they are returned, every time"
        (1..100).every { context.getBeanAsync(type, second).toCompletableFuture().isDone() }
        (1..100).every { context.findBeanAsync(type, second).toCompletableFuture().isDone() }

        when:
        CompletionStage<?> lookup = context.getBeanAsync(type, second)
        CompletionStage<Optional<?>> find = context.findBeanAsync(type, second)

        then:
        lookup.toCompletableFuture().get().is(bean)
        find.toCompletableFuture().get().get().is(bean)

        and: "a lookup of a singleton not yet created still creates it"
        context.getBeanAsync(type, Qualifiers.byName('first')).toCompletableFuture().get(10, TimeUnit.SECONDS)
            .is(context.getBean(type, Qualifiers.byName('first')))

        cleanup:
        context.close()
    }

    void 'a failure to propagate the context of the caller to the lookup fails the stage'() {
        given:
        ApplicationContext context = buildContext("""
package asynccreation.propagation;

import jakarta.inject.Singleton;

$EVENTS

@Singleton
class Service {
}
""")
        Class<?> type = context.classLoader.loadClass('asynccreation.propagation.Service')
        ThreadPropagatedContextElement<Object> failing = new ThreadPropagatedContextElement<Object>() {
            @Override
            Object updateThreadContext() {
                if (Thread.currentThread().isVirtual()) {
                    throw new IllegalStateException("cannot propagate")
                }
                return null
            }

            @Override
            void restoreThreadContext(Object oldState) {
            }
        }

        when:
        CompletionStage<?> stage = PropagatedContext.getOrEmpty().plus(failing).propagate({ context.getBeanAsync(type) } as java.util.function.Supplier)
        stage.toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof IllegalStateException
        e.cause.message == 'cannot propagate'

        cleanup:
        context.close()
    }

    void 'the asynchronous lookups belong to the bean context, not to a resolution context'() {
        expect: "a resolution context is bound to one lookup, which its state and lifetime cannot be shared with"
        BeanResolutionContext.methods.findAll { it.name in ['getBeanAsync', 'findBeanAsync'] }.isEmpty()
        BeanContext.methods.findAll { it.name in ['getBeanAsync', 'findBeanAsync'] }.size() == 8
    }

    private static List<String> log(ApplicationContext context, String pkg) {
        new ArrayList<>(context.classLoader.loadClass(pkg + '.Events').LOG as List<String>)
    }

    /**
     * The gate the async lifecycle methods of a spec wait for. It opens by itself after a while, so that a lookup that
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
