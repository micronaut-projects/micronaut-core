package io.micronaut.messaging

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.discovery.event.AbstractServiceInstanceEvent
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
    void "a messaging application publishes the application events and no service instance events for #properties"() {
        given:
        ApplicationContext context = ApplicationContext.run(properties + ['spec.name': 'MessagingStartupEventsSpec'])
        EmbeddedApplication<?> application = context.getBean(EmbeddedApplication)
        EventRecorder recorder = context.getBean(EventRecorder)

        when:
        application.start()

        then:
        application instanceof MessagingApplication
        recorder.events == [ApplicationStartupEvent]

        when:
        application.stop()

        then:
        recorder.events.toSet() == [ApplicationStartupEvent, ApplicationShutdownEvent].toSet()

        cleanup:
        context.close()

        where:
        properties << [[:], ['micronaut.application.name': 'demo']]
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
        final List<Class<?>> events = []

        @Override
        void onApplicationEvent(Object event) {
            events.add(event.class)
        }

        @Override
        boolean supports(Object event) {
            event instanceof ApplicationStartupEvent || event instanceof ApplicationShutdownEvent || event instanceof AbstractServiceInstanceEvent
        }
    }
}
