package io.micronaut.runtime.event.annotation.factory

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import spock.lang.Issue
import spock.util.concurrent.PollingConditions

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/756")
class ReplacedEventListenerSpec extends AbstractTypeElementSpec {

    void "a produced bean listens in place of the listener class it replaces: #scenario"() {
        given:
        ApplicationContext context = buildContext('listener.Listener', """
package listener;

import io.micronaut.aop.*;
import io.micronaut.context.annotation.*;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.scheduling.annotation.Async;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.lang.annotation.*;
import java.util.concurrent.atomic.AtomicInteger;

class Created {
}

@Around
@Retention(RetentionPolicy.RUNTIME)
@interface Advised {
}

@Singleton
@InterceptorBean(Advised.class)
class AdvisedInterceptor implements MethodInterceptor<Object, Object> {
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return context.proceed();
    }
}

interface Contract {
    $interfaceAnnotations
    void onCreated(Created event);
}

$classAnnotations
class Listener implements Contract {
    final AtomicInteger received = new AtomicInteger();
    final AtomicInteger packagePrivateReceived = new AtomicInteger();
    String origin = "class";
    volatile String thread;
    $constructor

    $methodAnnotations
    public void onCreated(Created event) {
        thread = Thread.currentThread().getName();
        received.incrementAndGet();
    }

    @EventListener
    void onCreatedPackagePrivate(Created event) {
        packagePrivateReceived.incrementAndGet();
    }

    public int received() {
        return received.get();
    }

    public int packagePrivateReceived() {
        return packagePrivateReceived.get();
    }

    public String thread() {
        return thread;
    }

    public String origin() {
        return origin;
    }
}

@Factory
class ListenerFactory {
    $producer
    ${field ? 'Listener listener = create();' : 'Listener listener() { return create(); }'}

    private static Listener create() {
        Listener listener = new Listener();
        listener.origin = "factory";
        return listener;
    }
}
""", true)
        def listener = getBean(context, 'listener.Listener')
        def eventConstructor = context.classLoader.loadClass('listener.Created').getDeclaredConstructor()
        eventConstructor.accessible = true

        when:
        context.publishEvent(eventConstructor.newInstance())

        then:
        listener.origin() == 'factory'
        new PollingConditions(timeout: 5).eventually {
            assert listener.received() == 1
            assert listener.packagePrivateReceived() == 1
        }
        listener.thread().startsWith('scheduled-executor') == methodAnnotations.contains('@Async')

        cleanup:
        context.close()

        where:
        scenario                 | classAnnotations      | interfaceAnnotations | methodAnnotations       | producer                                          | field | constructor
        'method'                 | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Replaces(Listener.class)'             | false | ''
        'field'                  | '@Singleton'          | ''                   | '@EventListener'        | '@Bean @Singleton @Replaces(Listener.class)'       | true | ''
        'listener on interface'  | '@Singleton'          | '@EventListener'     | ''                      | '@Singleton @Replaces(Listener.class)'             | false | ''
        'async listener'         | '@Singleton'          | ''                   | '@EventListener @Async' | '@Singleton @Replaces(Listener.class)'             | false | ''
        'primary, not replacing' | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Primary'                              | false | ''
        'executable product'     | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Executable @Replaces(Listener.class)' | false | ''
        'named class'            | '@Named("events")'    | ''                   | '@EventListener'        | '@Singleton @Named("events") @Replaces(Listener.class)' | false | ''
        'advised async listener' | '@Singleton @Advised' | ''                   | '@EventListener @Async' | '@Singleton @Replaces(Listener.class)'             | false | ''
        'advised class'          | '@Singleton @Advised' | ''                   | '@EventListener'        | '@Singleton @Replaces(Listener.class)'             | false | ''
        'injected constructor'   | ''                    | ''                   | '@EventListener'        | '@Singleton @Replaces(Listener.class)'             | false | '@jakarta.inject.Inject Listener() { }'
    }

    void "the advice of a listener method follows the scope of the produced bean: #scope"() {
        given:
        ApplicationContext context = buildContext('listener.Listener', """
package listener;

import io.micronaut.aop.*;
import io.micronaut.context.InterceptionTarget;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.*;
import io.micronaut.context.scope.*;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import jakarta.inject.Scope;
import jakarta.inject.Singleton;
import java.lang.annotation.*;
import java.util.*;

class Created {
}

class Log {
    public static final List<Object> LISTENERS = new ArrayList<>();
    public static final List<Object> INTERCEPTORS = new ArrayList<>();
    public static final List<Class<?>> TARGETS = new ArrayList<>();
    public static final List<Object> DESTROYED = new ArrayList<>();
    public static final List<Object> QUALIFIERS = new ArrayList<>();
}

@Scope
@Retention(RetentionPolicy.RUNTIME)
@interface Held {
}

@Singleton
class HeldScope extends AbstractConcurrentCustomScope<Held> {
    private final Map<BeanIdentifier, CreatedBean<?>> beans = new HashMap<>();

    HeldScope() {
        super(Held.class);
    }

    protected Map<BeanIdentifier, CreatedBean<?>> getScopeMap(boolean forCreation) {
        return beans;
    }

    public boolean isRunning() {
        return true;
    }

    public void close() {
        destroyScope(beans);
    }
}

@Around
@Retention(RetentionPolicy.RUNTIME)
@interface Advised {
}

@Prototype
@InterceptorBean(Advised.class)
class AdvisedInterceptor implements MethodInterceptor<Object, Object> {
    private final InterceptionTarget target;

    AdvisedInterceptor(InterceptionTarget target) {
        this.target = target;
    }

    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Log.INTERCEPTORS.add(this);
        Log.TARGETS.add(target.definition().getBeanType());
        return context.proceed();
    }

    @PreDestroy
    void destroyed() {
        Log.DESTROYED.add(this);
    }
}

@$scope
$qualifier
class Listener {
    @Advised
    @EventListener
    void onCreated(Created event) {
        Log.LISTENERS.add(this);
    }
}

@Factory
class ListenerFactory {
    @$scope
    $producedQualifier
    @Replaces(Listener.class)
    Listener listener(@Nullable Qualifier<Listener> qualifier) {
        Log.QUALIFIERS.add(String.valueOf(qualifier));
        return new Listener();
    }
}
""", true)
        def eventConstructor = context.classLoader.loadClass('listener.Created').getDeclaredConstructor()
        eventConstructor.accessible = true
        def log = { String name ->
            def field = context.classLoader.loadClass('listener.Log').getDeclaredField(name)
            field.accessible = true
            field.get(null) as List
        }

        when:
        2.times { context.publishEvent(eventConstructor.newInstance()) }

        then:
        log('LISTENERS').size() == 2
        log('LISTENERS').toUnique { System.identityHashCode(it) }.size() == instances
        log('INTERCEPTORS').size() == 2
        log('INTERCEPTORS').toUnique { System.identityHashCode(it) }.size() == instances
        log('TARGETS')*.name == ['listener.Listener'] * 2
        log('QUALIFIERS') == [producedFor] * instances

        when:
        if (scope == 'Held') {
            getBean(context, 'listener.HeldScope').close()
        }

        then:
        log('DESTROYED') == (scope == 'Held' ? log('INTERCEPTORS').take(1) : [])

        cleanup:
        context.close()

        where:
        scope       | qualifier          | producedQualifier | instances | producedFor
        'Singleton' | ''                 | ''                | 1         | 'null'
        'Prototype' | ''                 | ''                | 2         | 'null'
        'Held'      | ''                 | ''                | 1         | 'null'
        'Singleton' | '@Named("events")' | '@Any'            | 1         | "@Named('events')"
    }

    void "the interceptors of a scoped listener are destroyed with it if the instance is also a singleton"() {
        given:
        ApplicationContext context = buildContext('listener.Listener', """
package listener;

import io.micronaut.aop.*;
import io.micronaut.context.annotation.*;
import io.micronaut.context.scope.*;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import jakarta.inject.Scope;
import jakarta.inject.Singleton;
import java.lang.annotation.*;
import java.util.*;

@Scope
@Retention(RetentionPolicy.RUNTIME)
@interface Held {
}

@Singleton
class HeldScope extends AbstractConcurrentCustomScope<Held> {
    private final Map<BeanIdentifier, CreatedBean<?>> beans = new HashMap<>();

    HeldScope() {
        super(Held.class);
    }

    protected Map<BeanIdentifier, CreatedBean<?>> getScopeMap(boolean forCreation) {
        return beans;
    }

    public boolean isRunning() {
        return true;
    }

    public void close() {
        destroyScope(beans);
    }
}

@Around
@Retention(RetentionPolicy.RUNTIME)
@interface Advised {
}

@Prototype
@InterceptorBean(Advised.class)
class AdvisedInterceptor implements MethodInterceptor<Object, Object> {
    public static int calls;
    public static int destroyed;

    public Object intercept(MethodInvocationContext<Object, Object> context) {
        calls++;
        return context.proceed();
    }

    @PreDestroy
    void destroyed() {
        destroyed++;
    }
}

interface Shared {
}

@Held
class Listener implements Shared {
    @Advised
    @EventListener
    void onCreated(String event) {
    }
}

@Factory
class ListenerFactory {
    @Singleton
    @Named("shared")
    Shared shared() {
        return new Listener();
    }

    @Held
    @Replaces(Listener.class)
    Listener listener(@Named("shared") Shared shared) {
        return (Listener) shared;
    }
}
""", true)
        def count = { String name ->
            def field = context.classLoader.loadClass('listener.AdvisedInterceptor').getDeclaredField(name)
            field.accessible = true
            field.get(null)
        }

        when:
        2.times { context.publishEvent('created') }

        then:
        count('calls') == 2
        count('destroyed') == 0

        when:
        getBean(context, 'listener.HeldScope').close()

        then:
        count('destroyed') == 1

        cleanup:
        context.close()
    }

    void "an advised bean that a factory of another package produces listens with a protected method"() {
        given:
        ApplicationContext context = buildContext(new JavaFiles()
            .add('listener.Listener', """
package listener;

import io.micronaut.runtime.event.annotation.EventListener;

@Advised
@jakarta.inject.Singleton
public class Listener {
    private int received;

    @EventListener
    protected void onCreated(Created event) {
        received++;
    }

    public int received() {
        return received;
    }
}
""")
            .add('listener.Created', """
package listener;

public class Created {
}
""")
            .add('listener.Advised', """
package listener;

import io.micronaut.aop.Around;
import java.lang.annotation.*;

@Around
@Retention(RetentionPolicy.RUNTIME)
public @interface Advised {
}
""")
            .add('listener.AdvisedInterceptor', """
package listener;

import io.micronaut.aop.*;

@jakarta.inject.Singleton
@InterceptorBean(Advised.class)
public class AdvisedInterceptor implements MethodInterceptor<Object, Object> {
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        return context.proceed();
    }
}
""")
            .add('other.ListenerFactory', """
package other;

import io.micronaut.context.annotation.*;
import jakarta.inject.Singleton;
import listener.Listener;

@Factory
public class ListenerFactory {
    @Singleton
    @Replaces(Listener.class)
    Listener listener() {
        return new Listener();
    }
}
"""), true)

        when:
        context.publishEvent(context.classLoader.loadClass('listener.Created').getDeclaredConstructor().newInstance())

        then:
        getBean(context, 'listener.Listener').received() == 1

        cleanup:
        context.close()
    }
}
