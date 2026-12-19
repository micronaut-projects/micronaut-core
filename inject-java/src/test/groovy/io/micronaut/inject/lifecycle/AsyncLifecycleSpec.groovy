package io.micronaut.inject.lifecycle

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext

/**
 * A lifecycle method may complete asynchronously, returning a CompletionStage or a Publisher, done once it terminates: the
 * callbacks of a phase run in order, each once the one before it completed, and a synchronous lookup of the bean
 * returns it once its @PostConstruct methods completed.
 */
class AsyncLifecycleSpec extends AbstractTypeElementSpec {

    private static final String EVENTS = '''
class Events {
    static final java.util.List<String> LOG = java.util.Collections.synchronizedList(new java.util.ArrayList<>());

    static java.util.concurrent.CompletableFuture<Void> later(String event) {
        return java.util.concurrent.CompletableFuture.runAsync(
            () -> LOG.add(event),
            java.util.concurrent.CompletableFuture.delayedExecutor(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        );
    }
}
'''

    void 'async @PostConstruct methods run in order and a lookup returns the bean once they completed'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.order;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

class Base {
    @PostConstruct
    CompletionStage<Void> first() {
        Events.LOG.add("first started");
        return Events.later("first completed");
    }
}

@Singleton
class Service extends Base {
    @PostConstruct
    void second() {
        Events.LOG.add("second");
    }

    @PostConstruct
    CompletionStage<Void> third() {
        Events.LOG.add("third started");
        return Events.later("third completed");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.order.Service'))

        then: "each callback started once the one before it completed, and the lookup returned once the last did"
        log(context, 'asynclifecycle.order') == ['first started', 'first completed', 'second', 'third started', 'third completed']

        cleanup:
        context.close()
    }

    void 'the failure of an async @PostConstruct fails the creation of the bean'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.failure;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    CompletionStage<Void> init() {
        return CompletableFuture.supplyAsync(() -> {
            throw new IllegalStateException("init failed");
        });
    }

    @PostConstruct
    void after() {
        Events.LOG.add("after");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.failure.Service'))

        then:
        Throwable e = thrown(Throwable)
        causes(e).any { it.message == 'init failed' }
        log(context, 'asynclifecycle.failure').isEmpty()

        cleanup:
        context.close()
    }

    void 'a private async @PostConstruct is waited for'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.privatecallback;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    private CompletionStage<Void> init() {
        return Events.later("init completed");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.privatecallback.Service'))

        then:
        log(context, 'asynclifecycle.privatecallback') == ['init completed']

        cleanup:
        context.close()
    }

    void 'async @PreDestroy and @Bean(preDestroy) methods are waited for when the context closes'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.destroy;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PreDestroy
    CompletionStage<Void> destroy() {
        return Events.later("service destroyed");
    }
}

class Client {
    CompletionStage<Void> closeAsync() {
        return Events.later("client closed");
    }
}

@Factory
class ClientFactory {
    @Singleton
    @Bean(preDestroy = "closeAsync")
    Client client() {
        return new Client();
    }
}
""")
        context.getBean(context.classLoader.loadClass('asynclifecycle.destroy.Service'))
        context.getBean(context.classLoader.loadClass('asynclifecycle.destroy.Client'))
        List<String> log = context.classLoader.loadClass('asynclifecycle.destroy.Events').LOG

        when:
        context.close()

        then:
        log.containsAll(['service destroyed', 'client closed'])
    }

    void 'a @PostConstruct returning a Mono is waited for'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.mono;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import java.time.Duration;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    Mono<Void> init() {
        return Mono.delay(Duration.ofMillis(50)).doOnNext(tick -> Events.LOG.add("init completed")).then();
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.mono.Service'))

        then:
        log(context, 'asynclifecycle.mono') == ['init completed']

        cleanup:
        context.close()
    }

    void 'a @PostConstruct returning a Publisher is waited for until it terminates, not until its first value'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.publisherterminal;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.time.Duration;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    Flux<String> init() {
        return Flux.just("ready")
            .concatWith(Mono.delay(Duration.ofMillis(50)).doOnNext(tick -> Events.LOG.add("init completed")).then(Mono.empty()));
    }

    @PostConstruct
    void after() {
        Events.LOG.add("after");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.publisherterminal.Service'))

        then:
        log(context, 'asynclifecycle.publisherterminal') == ['init completed', 'after']

        cleanup:
        context.close()
    }

    void 'a Publisher failing after its first value fails the creation of the bean'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.publisherfailure;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.time.Duration;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    Flux<String> init() {
        return Flux.just("ready")
            .concatWith(Mono.delay(Duration.ofMillis(50)).then(Mono.error(new IllegalStateException("init failed"))));
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.publisherfailure.Service'))

        then:
        Throwable e = thrown(Throwable)
        causes(e).any { it.message == 'init failed' }

        cleanup:
        context.close()
    }

    void 'the arguments of a lifecycle method are resolved once the method before it completed'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.arguments;

import io.micronaut.context.annotation.Prototype;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletionStage;

$EVENTS

@Prototype
class Probe {
    Probe() {
        Events.LOG.add("probe created");
    }
}

@Singleton
class Service {
    @PostConstruct
    CompletionStage<Void> first() {
        return Events.later("first completed");
    }

    @PostConstruct
    void second(Probe probe) {
        Events.LOG.add("second");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.arguments.Service'))

        then:
        log(context, 'asynclifecycle.arguments') == ['first completed', 'probe created', 'second']

        cleanup:
        context.close()
    }

    void 'an async @PostConstruct of a bean whose lifecycle is intercepted is waited for'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.intercepted;

import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.InterceptorBindingDefinitions;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.concurrent.CompletionStage;

$EVENTS

@Retention(RetentionPolicy.RUNTIME)
@InterceptorBindingDefinitions(@InterceptorBinding(kind = InterceptorKind.POST_CONSTRUCT))
@interface Traced {
}

@Singleton
@InterceptorBean(Traced.class)
class TracedInterceptor implements MethodInterceptor<Object, Object> {
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Events.LOG.add("before");
        Object result = context.proceed();
        Events.LOG.add("after");
        return result;
    }
}

@Singleton
@Traced
class Service {
    @PostConstruct
    CompletionStage<Void> init() {
        return Events.later("init completed");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.intercepted.Service'))

        then:
        log(context, 'asynclifecycle.intercepted') == ['before', 'init completed', 'after']

        cleanup:
        context.close()
    }

    void 'a lifecycle method declared to return Object is not waited for, whatever it returns, next to an async one'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.declaredobject;

import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import java.util.concurrent.CompletionStage;

$EVENTS

@Singleton
class Service {
    @PostConstruct
    Object init() {
        return Mono.fromRunnable(() -> Events.LOG.add("subscribed"));
    }

    @PostConstruct
    CompletionStage<Void> other() {
        return Events.later("other completed");
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.declaredobject.Service'))

        then: "the declared return type decides, as it does for a lone method"
        log(context, 'asynclifecycle.declaredobject') == ['other completed']

        cleanup:
        context.close()
    }

    void 'an intercepted lifecycle method declared to return Object is not waited for, whatever it returns'() {
        given:
        ApplicationContext context = buildContext("""
package asynclifecycle.interceptedobject;

import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.InterceptorBinding;
import io.micronaut.aop.InterceptorBindingDefinitions;
import io.micronaut.aop.InterceptorKind;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import reactor.core.publisher.Mono;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

$EVENTS

@Retention(RetentionPolicy.RUNTIME)
@InterceptorBindingDefinitions(@InterceptorBinding(kind = InterceptorKind.POST_CONSTRUCT))
@interface Traced {
}

@Singleton
@InterceptorBean(Traced.class)
class TracedInterceptor implements MethodInterceptor<Object, Object> {
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Events.LOG.add("before");
        Object result = context.proceed();
        Events.LOG.add("after");
        return result;
    }
}

@Singleton
@Traced
class Service {
    @PostConstruct
    Object init() {
        return Mono.fromRunnable(() -> Events.LOG.add("subscribed"));
    }
}
""")

        when:
        context.getBean(context.classLoader.loadClass('asynclifecycle.interceptedobject.Service'))

        then: "as without interception"
        log(context, 'asynclifecycle.interceptedobject') == ['before', 'after']

        cleanup:
        context.close()
    }

    private static List<String> log(ApplicationContext context, String pkg) {
        new ArrayList<>(context.classLoader.loadClass(pkg + '.Events').LOG as List<String>)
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
