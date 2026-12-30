package io.micronaut.runtime.event.annotation.factory

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.event.ApplicationEventListener
import spock.lang.Issue
import spock.util.concurrent.PollingConditions

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/756")
class FactoryEventListenerSpec extends AbstractTypeElementSpec {

    private static final String LISTENER = '''
class Listener extends Base {
    public Listener() { }
    Listener(String name) { super(name); }
    @EventListener void onCreated(Created event) { received(); }
}
'''

    void "a produced bean listens: factory=#factory, on interface=#onInterface, async=#async, returns #returned"() {
        given:
        String annotations = '@EventListener ' + (async ? '@Async("scheduled")' : '')
        ApplicationContext context = context("""
interface Service {
    ${onInterface ? annotations : ''}
    void onCreated(Created event);
}

${factory ? '' : '@Singleton'}
class ServiceImpl extends Base implements Service {
    ${onInterface ? '' : annotations}
    public void onCreated(Created event) { received(); }
}

${factory ? "@Factory class ServiceFactory { @Bean @Singleton $returned service() { return new ServiceImpl(); } }" : ''}
""")

        when:
        publish(context)

        then:
        context.getBeansOfType(context.classLoader.loadClass('listener.Service')).size() == 1
        new PollingConditions(timeout: 5).eventually {
            assert received(context) == ['default': 1]
        }
        // @Async is not inherited, so an overriding method has to declare it itself
        thread(context).startsWith('scheduled-executor') == (async && !(onInterface && returned != 'Service'))

        cleanup:
        context.close()

        where:
        factory | onInterface | async | returned
        true    | true        | false | 'Service'
        true    | true        | true  | 'Service'
        true    | true        | false | 'ServiceImpl'
        true    | true        | true  | 'ServiceImpl'
        true    | false       | false | 'ServiceImpl'
        true    | false       | true  | 'ServiceImpl'
        false   | true        | false | '-'
        false   | true        | true  | '-'
        false   | false       | false | '-'
        false   | false       | true  | '-'
    }

    void "each available produced bean receives the event once: #scenario"() {
        given:
        ApplicationContext context = context(LISTENER + source)

        when:
        publish(context)
        publish(context)

        then:
        received(context) == expected.collectEntries { [it, scenario == 'prototype' ? 1 : 2] }

        cleanup:
        context.close()

        where:
        scenario               | expected   | source
        'field'                | ['f']      | '@Factory class F { @Bean @Singleton Listener f = new Listener("f"); }'
        'same type, unnamed'   | ['a', 'b'] | '@Factory class F { @Singleton Listener a() { return new Listener("a"); } @Singleton Listener b() { return new Listener("b"); } }'
        'overloaded'           | ['a', 'b'] | '@Factory class F { @Singleton Listener a() { return new Listener("a"); } @Singleton Listener a(ApplicationContext c) { return new Listener("b"); } }'
        'named and primary'    | ['a', 'b'] | '@Factory class F { @Singleton @Named("a") Listener a() { return new Listener("a"); } @Singleton @Primary Listener b() { return new Listener("b"); } }'
        'two factories'        | ['a', 'b'] | '@Factory class F { @Singleton Listener l() { return new Listener("a"); } } @Factory class G { @Singleton Listener l() { return new Listener("b"); } }'
        'each bean'            | ['a', 'b'] | '''@Factory class F {
            @Singleton @Named("a") StringBuilder a() { return new StringBuilder("a"); }
            @Singleton @Named("b") StringBuilder b() { return new StringBuilder("b"); }
            @EachBean(StringBuilder.class) Listener listener(StringBuilder name) { return new Listener(name.toString()); } }'''
        'replaced factory'     | ['b']      | '@Factory class F { @Singleton Listener a() { return new Listener("a"); } } @Factory class G { @Singleton @Replaces(value = Listener.class, factory = F.class) Listener b() { return new Listener("b"); } }'
        'missing requirement'  | []         | '@Factory class F { @Singleton @Requires(property = "nope") Listener a() { return new Listener("a"); } }'
        'missing beans'        | ['a']      | '@Factory class F { @Singleton @Requires(missingBeans = Listener.class) Listener a() { return new Listener("a"); } }'
        'prototype'            | ['1', '2'] | '@Factory class F { int n; @Prototype Listener a() { return new Listener(String.valueOf(++n)); } }'
        'disabled by factory'  | ['b']      | '@Factory class F { @Singleton Listener a() { throw new io.micronaut.context.exceptions.DisabledBeanException("off"); } @Singleton Listener b() { return new Listener("b"); } }'
        'null bean'            | ['b']      | '@Factory class F { @Singleton @io.micronaut.core.annotation.Nullable Listener a() { return null; } @Singleton Listener b() { return new Listener("b"); } }'
        'typed as interface'   | ['a']      | 'interface Service { } class Typed extends Listener implements Service { Typed() { super("a"); } } @Factory class F { @Singleton @Bean(typed = Service.class) Typed a() { return new Typed(); } }'
        'executable'           | ['a']      | '@Factory class F { @Singleton @Executable Listener a() { return new Listener("a"); } }'
        'advised'              | ['a']      | '@Factory class F { @Singleton @Advised Listener a() { return new Listener("a"); } }'
        'preDestroy and typed' | ['a']      | '@Factory class F { @Singleton @Bean(preDestroy = "stop", typed = Listener.class) Listener a() { return new Listener("a"); } }'
    }

    void "the bean for any qualifier that listens is the one a lookup without a qualifier returns: async=#async"() {
        given:
        ApplicationContext context = context("""
class Listener extends Base {
    public int events;
    @EventListener ${async ? '@Async' : ''} void onCreated(Created event) { events++; received(); }
}
@Factory class F { @Singleton @Any Listener listener() { return new Listener(); } }
""")
        def listener = getBean(context, 'listener.Listener')
        def events = listener.getClass().getDeclaredField('events')
        events.accessible = true

        when:
        publish(context)

        then:
        new PollingConditions(timeout: 5).eventually {
            assert events.get(listener) == 1
        }

        cleanup:
        context.close()

        where:
        async << [false, true]
    }

    void "adapters of produced beans are ordered by #scenario"() {
        given:
        ApplicationContext context = context("""
class Listener extends Base {
    Listener(String name) { super(name); }
    $method @EventListener void onCreated(Created event) { received(); }
}
@Factory class F {
    @Singleton @Order(2) Listener a() { return new Listener("a"); }
    @Singleton @Order(1) Listener b() { return new Listener("b"); }
}
""")

        expect:
        context.getBeanDefinitions(ApplicationEventListener)
            .findAll { it.beanType.name.startsWith('listener.') }*.order.sort() == orders

        cleanup:
        context.close()

        where:
        scenario           | method      | orders
        'factory method'   | ''          | [1, 2]
        'adapted method'   | '@Order(5)' | [5, 5]
    }

    void "a final listener method of an advised produced bean fails to compile"() {
        when:
        context('''
class Listener extends Base {
    @EventListener public final void onCreated(Created event) { received(); }
}
@Factory class F { @Singleton @Advised Listener listener() { return new Listener(); } }
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('declares the adapted method [onCreated] final')
    }

    void "a method adapted to an interface that returns a value adds no adapter for a produced bean: advised=#advised, final=#isFinal"() {
        given:
        ApplicationContext context = context("""
@Adapter(java.util.function.BooleanSupplier.class)
@Retention(RetentionPolicy.RUNTIME)
@interface Check {
}
class Checks {
    @Check public ${isFinal ? 'final' : ''} boolean check() { return true; }
}
@Factory class F { @Singleton ${advised ? '@Advised' : ''} Checks checks() { return new Checks(); } }
""")

        expect:
        !context.containsBean(java.util.function.BooleanSupplier)

        cleanup:
        context.close()

        where:
        advised | isFinal
        false   | false
        false   | true
        true    | false
        true    | true
    }

    void "the advice of a listener belongs to the producer that is called when two return the same instance"() {
        given:
        ApplicationContext context = context('''
@Around
@Retention(RetentionPolicy.RUNTIME)
@interface Traced {
}
@Prototype
@InterceptorBean(Traced.class)
class TracedInterceptor implements MethodInterceptor<Object, Object> {
    public static final List<String> TARGETS = new ArrayList<>();
    private final io.micronaut.context.InterceptionTarget target;
    TracedInterceptor(io.micronaut.context.InterceptionTarget target) { this.target = target; }
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        TARGETS.add(target.definition().stringValue(Named.class).get());
        return context.proceed();
    }
}
class Listener extends Base {
    @Traced @EventListener void onCreated(Created event) { received(); }
}
@Factory class F {
    private final Listener shared = new Listener();
    @Singleton @Named("a") Listener a() { return shared; }
    @Singleton @Named("b") Listener b() { return shared; }
}
''')

        when:
        publish(context)
        publish(context)
        def targets = context.classLoader.loadClass('listener.TracedInterceptor').getDeclaredField('TARGETS')
        targets.accessible = true

        then:
        (targets.get(null) as List).sort() == ['a', 'a', 'b', 'b']

        cleanup:
        context.close()
    }

    private ApplicationContext context(String source) {
        ApplicationContext context = buildContext('listener.Created', """
package listener;

import io.micronaut.aop.*;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.*;
import io.micronaut.core.annotation.Order;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.scheduling.annotation.Async;
import jakarta.inject.*;
import java.lang.annotation.*;
import java.util.*;
import java.util.concurrent.*;

class Created {
}

class Log {
    public static final Map<String, Integer> RECEIVED = new ConcurrentHashMap<>();
    public static volatile String thread;
}

abstract class Base {
    private final String name;
    Base() { this("default"); }
    Base(String name) { this.name = name; }
    void received() {
        Log.thread = Thread.currentThread().getName();
        Log.RECEIVED.merge(name, 1, Integer::sum);
    }
    public void stop() { }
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
$source
""", true)
        return context
    }

    private static void publish(ApplicationContext context) {
        def constructor = context.classLoader.loadClass('listener.Created').getDeclaredConstructor()
        constructor.accessible = true
        context.publishEvent(constructor.newInstance())
    }

    private static Object log(ApplicationContext context, String name) {
        def field = context.classLoader.loadClass('listener.Log').getDeclaredField(name)
        field.accessible = true
        return field.get(null)
    }

    private static Map received(ApplicationContext context) {
        return new HashMap(log(context, 'RECEIVED') as Map)
    }

    private static String thread(ApplicationContext context) {
        return log(context, 'thread')
    }
}
