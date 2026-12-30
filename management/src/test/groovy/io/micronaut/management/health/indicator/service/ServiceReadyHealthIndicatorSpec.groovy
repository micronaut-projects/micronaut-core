package io.micronaut.management.health.indicator.service

import io.micronaut.context.ApplicationContext
import io.micronaut.discovery.ServiceInstance
import io.micronaut.discovery.event.ServiceReadyEvent
import io.micronaut.health.HealthStatus
import io.micronaut.management.endpoint.health.HealthEndpoint
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.runtime.server.event.ServerStartupEvent
import reactor.core.publisher.Mono
import spock.lang.Specification

class ServiceReadyHealthIndicatorSpec extends Specification {
    void "bean of type ServiceReadyHealthIndicatorConfiguration does not exist if you set endpoints.health.service.enabled=false"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run([(ServiceReadyHealthIndicator.ENABLED): 'false'])

        expect:
        !applicationContext.containsBean(ServiceReadyHealthIndicator)

        cleanup:
        applicationContext.close()
    }

    void "bean of type ServiceReadyHealthIndicatorConfiguration exists by default"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run()

        expect:
        applicationContext.containsBean(ServiceReadyHealthIndicator)

        cleanup:
        applicationContext.close()
    }

    void "a named server is ready once it publishes ServiceReadyEvent"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run(['micronaut.application.name': 'demo'])
        ServiceReadyHealthIndicator indicator = applicationContext.getBean(ServiceReadyHealthIndicator)

        when:
        indicator.onApplicationStarted(new ServerStartupEvent(Stub(EmbeddedServer)))

        then:
        Mono.from(indicator.result).block().status == HealthStatus.DOWN

        when:
        indicator.onServiceStarted(new ServiceReadyEvent(ServiceInstance.of('demo', 'localhost', 8080)))

        then:
        Mono.from(indicator.result).block().status == HealthStatus.UP

        cleanup:
        applicationContext.close()
    }

    void "an unnamed server is ready once it publishes ServerStartupEvent"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run()
        ServiceReadyHealthIndicator indicator = applicationContext.getBean(ServiceReadyHealthIndicator)

        when:
        indicator.onApplicationStarted(new ServerStartupEvent(Stub(EmbeddedServer)))

        then:
        Mono.from(indicator.result).block().status == HealthStatus.UP

        cleanup:
        applicationContext.close()
    }
}
