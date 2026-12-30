package io.micronaut.messaging

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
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
        instance.host == null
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

        @Override
        void onApplicationEvent(Object event) {
            events.add(event)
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
}
