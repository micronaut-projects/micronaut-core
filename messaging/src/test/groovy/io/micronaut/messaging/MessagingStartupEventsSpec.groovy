package io.micronaut.messaging

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.core.annotation.Order
import io.micronaut.core.order.Ordered
import io.micronaut.discovery.EmbeddedApplicationInstance
import io.micronaut.discovery.ServiceInstance
import io.micronaut.discovery.event.AbstractServiceInstanceEvent
import io.micronaut.discovery.event.ServiceReadyEvent
import io.micronaut.discovery.event.ServiceStoppedEvent
import io.micronaut.discovery.registration.AutoRegistration
import io.micronaut.discovery.registration.RegistrationConfiguration
import io.micronaut.health.HealthStatus
import io.micronaut.management.health.indicator.service.ServiceReadyHealthIndicator
import io.micronaut.runtime.EmbeddedApplication
import io.micronaut.runtime.event.ApplicationShutdownEvent
import io.micronaut.runtime.event.ApplicationStartupEvent
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.Issue
import spock.lang.Specification

class MessagingStartupEventsSpec extends Specification {

    @Issue(["https://github.com/micronaut-projects/micronaut-core/issues/2600",
            "https://github.com/micronaut-projects/micronaut-core/issues/7868"])
    void "a messaging application publishes the application events, and the service events if it has a name, for #properties"() {
        given:
        ApplicationContext context = ApplicationContext.run(properties + ['spec.name': 'MessagingStartupEventsSpec'])
        EmbeddedApplication<?> application = context.getBean(EmbeddedApplication)
        EventRecorder recorder = context.getBean(EventRecorder)

        when:
        application.start()

        then:
        application instanceof MessagingApplication
        recorder.events*.class == [ApplicationStartupEvent] + ready

        when:
        application.stop()

        then:
        recorder.events*.class.contains(ApplicationShutdownEvent)
        recorder.events.findAll { it instanceof AbstractServiceInstanceEvent }*.class == ready + stopped

        cleanup:
        context.close()

        where:
        properties                             | ready               | stopped
        [:]                                    | []                  | []
        ['micronaut.application.name': 'demo'] | [ServiceReadyEvent] | [ServiceStoppedEvent]
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/7868")
    void "the service events expose an instance that is not registered with service discovery"() {
        given:
        ApplicationContext context = ApplicationContext.run([
                'spec.name'                              : 'MessagingStartupEventsSpec',
                'micronaut.application.name'             : 'demo',
                'micronaut.application.instance.id'      : 'one',
                'micronaut.application.instance.metadata': [foo: 'bar']
        ])
        EmbeddedApplication<?> application = context.getBean(EmbeddedApplication)

        when:
        application.start()
        ServiceInstance instance = context.getBean(EventRecorder).events.find { it instanceof ServiceReadyEvent }.source
        def registration = context.getBean(RecordingRegistration)

        then:
        instance instanceof EmbeddedApplicationInstance
        instance.embeddedApplication.is(application)
        instance.id == 'demo'
        instance.instanceId.get() == 'one'
        instance.metadata.get('foo', String).get() == 'bar'
        instance.host == ''
        instance.port == -1
        !instance.secure

        when:
        application.stop()

        then:
        registration.calls == []

        when: "an instance with an address is ready"
        registration.onApplicationEvent(new ServiceReadyEvent(ServiceInstance.of('demo', 'localhost', 8080)))

        then:
        registration.calls == ['register demo']

        cleanup:
        context.close()
    }

    void "the name #name is never read as an address"() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'MessagingStartupEventsSpec', 'micronaut.application.name': name])

        when:
        context.getBean(EmbeddedApplication).start()
        ServiceInstance instance = context.getBean(EventRecorder).events.find { it instanceof ServiceReadyEvent }.source

        then:
        instance.URI.opaque
        instance.URI.host == null
        instance.host == ''
        instance.port == -1

        cleanup:
        context.close()

        where:
        name << ['demo', '//worker:9000', 'a b#c?d%']
    }

    void "starting a running application again does not repeat the service events"() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'MessagingStartupEventsSpec', 'micronaut.application.name': 'demo'])
        EmbeddedApplication<?> application = context.getBean(EmbeddedApplication)
        EventRecorder recorder = context.getBean(EventRecorder)

        when:
        application.start()
        application.start()
        application.stop()
        def serviceEvents = recorder.events.findAll { it instanceof AbstractServiceInstanceEvent }

        then:
        serviceEvents*.class == [ServiceReadyEvent, ServiceStoppedEvent]
        serviceEvents[0].source.is(serviceEvents[1].source)

        cleanup:
        context.close()
    }

    void "each application in a context has its own service events"() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'MessagingStartupEventsSpec', 'micronaut.application.name': 'demo'])
        EventRecorder recorder = context.getBean(EventRecorder)
        def first = context.getBean(MessagingApplication)
        def second = new MessagingApplication(context, first.applicationConfiguration)

        when:
        first.start()
        second.start()
        // the event alone, since stop() also stops the context that the applications share
        context.publishEvent(new ApplicationShutdownEvent(second))
        def serviceEvents = recorder.events.findAll { it instanceof AbstractServiceInstanceEvent }

        then:
        serviceEvents*.class == [ServiceReadyEvent, ServiceReadyEvent, ServiceStoppedEvent]
        serviceEvents[0].source.embeddedApplication.is(first)
        serviceEvents[1].source.embeddedApplication.is(second)
        serviceEvents[2].source.is(serviceEvents[1].source)

        when:
        context.publishEvent(new ApplicationShutdownEvent(first))

        then:
        recorder.events.findAll { it instanceof ServiceStoppedEvent }.last().source.is(serviceEvents[0].source)

        cleanup:
        context.close()
    }

    void "a listener that got the ready event sees the same instance after another listener failed, with retry #retry"() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'MessagingStartupEventsSpec', 'micronaut.application.name': 'demo'])
        EmbeddedApplication<?> application = context.getBean(EmbeddedApplication)
        EventRecorder recorder = context.getBean(EventRecorder)
        FailingListener failing = context.getBean(FailingListener)
        failing.fail = true

        when:
        application.start()

        then:
        thrown(IllegalStateException)
        recorder.events.count { it instanceof ServiceReadyEvent } == 1

        when:
        failing.fail = false
        if (retry) {
            application.start()
        }
        application.stop()
        def serviceEvents = recorder.events.findAll { it instanceof AbstractServiceInstanceEvent }

        then:
        failing.received == (retry ? 1 : 0)
        serviceEvents*.class == [ServiceReadyEvent] * (retry ? 2 : 1) + [ServiceStoppedEvent]
        serviceEvents.every { it.source.is(serviceEvents[0].source) }

        cleanup:
        context.close()

        where:
        retry << [true, false]
    }

    void "a named messaging application is not ready while its startup listeners run"() {
        given:
        ApplicationContext context = ApplicationContext.run(['spec.name': 'MessagingStartupEventsSpec', 'micronaut.application.name': 'demo'])

        when:
        context.getBean(EmbeddedApplication).start()

        then:
        context.getBean(EventRecorder).statusDuringStartup == HealthStatus.DOWN
        Mono.from(context.getBean(ServiceReadyHealthIndicator).result).block().status == HealthStatus.UP

        cleanup:
        context.close()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/7868")
    void "a started messaging application is ready for #properties"() {
        given:
        ApplicationContext context = ApplicationContext.run(properties)
        ServiceReadyHealthIndicator indicator = context.getBean(ServiceReadyHealthIndicator)

        expect:
        Mono.from(indicator.result).block().status == HealthStatus.DOWN

        when:
        context.getBean(EmbeddedApplication).start()

        then:
        Mono.from(indicator.result).block().status == HealthStatus.UP

        cleanup:
        context.close()

        where:
        properties << [[:], ['micronaut.application.name': 'demo']]
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'MessagingStartupEventsSpec')
    static class EventRecorder implements ApplicationEventListener<Object> {
        final List<Object> events = []
        final ServiceReadyHealthIndicator indicator
        HealthStatus statusDuringStartup

        EventRecorder(ServiceReadyHealthIndicator indicator) {
            this.indicator = indicator
        }

        @Override
        void onApplicationEvent(Object event) {
            events.add(event)
            if (event instanceof ApplicationStartupEvent) {
                statusDuringStartup = Mono.from(indicator.result).block().status
            }
        }

        @Override
        boolean supports(Object event) {
            event instanceof ApplicationStartupEvent || event instanceof ApplicationShutdownEvent || event instanceof AbstractServiceInstanceEvent
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'MessagingStartupEventsSpec')
    static class RecordingRegistration extends AutoRegistration {
        final List<String> calls = []

        RecordingRegistration() {
            super(new RegistrationConfiguration() { })
        }

        @Override
        protected void pulsate(ServiceInstance instance, HealthStatus status) {
            calls.add('pulsate ' + instance.id)
        }

        @Override
        protected void deregister(ServiceInstance instance) {
            calls.add('deregister ' + instance.id)
        }

        @Override
        protected void register(ServiceInstance instance) {
            calls.add('register ' + instance.id)
        }
    }

    @Singleton
    @Order(Ordered.LOWEST_PRECEDENCE)
    @Requires(property = 'spec.name', value = 'MessagingStartupEventsSpec')
    static class FailingListener implements ApplicationEventListener<ServiceReadyEvent> {
        boolean fail
        int received

        @Override
        void onApplicationEvent(ServiceReadyEvent event) {
            if (fail) {
                throw new IllegalStateException('not ready')
            }
            received++
        }
    }
}
