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

    $methodAnnotations
    public void onCreated(Created event) {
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

        cleanup:
        context.close()

        where:
        scenario                 | classAnnotations      | interfaceAnnotations | methodAnnotations       | producer                                          | field
        'method'                 | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Replaces(Listener.class)'             | false
        'field'                  | '@Singleton'          | ''                   | '@EventListener'        | '@Bean @Singleton @Replaces(Listener.class)'       | true
        'listener on interface'  | '@Singleton'          | '@EventListener'     | ''                      | '@Singleton @Replaces(Listener.class)'             | false
        'async listener'         | '@Singleton'          | ''                   | '@EventListener @Async' | '@Singleton @Replaces(Listener.class)'             | false
        'primary, not replacing' | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Primary'                              | false
        'executable product'     | '@Singleton'          | ''                   | '@EventListener'        | '@Singleton @Executable @Replaces(Listener.class)' | false
        'advised class'          | '@Singleton @Advised' | ''                   | '@EventListener'        | '@Singleton @Replaces(Listener.class)'             | false
    }
}
