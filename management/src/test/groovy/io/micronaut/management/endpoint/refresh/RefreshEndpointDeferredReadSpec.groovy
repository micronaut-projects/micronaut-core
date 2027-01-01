package io.micronaut.management.endpoint.refresh

import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.Environment
import io.micronaut.context.env.PropertySource
import io.micronaut.context.event.ApplicationEventListener
import io.micronaut.runtime.context.scope.refresh.ConfigurationRefresher
import io.micronaut.runtime.context.scope.refresh.RefreshEvent
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Timeout(60)
class RefreshEndpointDeferredReadSpec extends Specification {

    void "the endpoint publishes the change of a refresh that could not wait for another one with its next refresh"() {
        given:
        Map<String, Object> data = ['deferred.value': 'a']
        CountDownLatch reached = new CountDownLatch(1)
        CountDownLatch release = new CountDownLatch(1)
        boolean armed = false
        PropertySource source = new PropertySource() {
            @Override
            String getName() { 'deferred' }

            @Override
            int getOrder() { 0 }

            @Override
            Object get(String key) { data.get(key) }

            @Override
            Iterator<String> iterator() {
                if (armed) {
                    armed = false
                    reached.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return Collections.emptyIterator()
                }
                return ['deferred.value'].iterator()
            }
        }
        List<RefreshEvent> events = []
        ApplicationContext context = ApplicationContext.builder().propertySources(source).start()
        context.registerSingleton(new RecordingListener(events))
        Environment environment = context.environment
        RefreshEndpoint endpoint = new RefreshEndpoint(context.getBean(ConfigurationRefresher))

        when: "the endpoint is called while another thread refreshes"
        armed = true
        Thread refresher = new Thread({ environment.refresh() })
        refresher.daemon = true
        refresher.start()
        assert reached.await(10, TimeUnit.SECONDS)
        data.put('deferred.value', 'b')
        String[] deferred = endpoint.refresh(null)
        release.countDown()
        refresher.join(10_000)

        then:
        !refresher.alive
        deferred.length == 0
        events.empty
        environment.getProperty('deferred.value', String).get() == 'b'

        when:
        String[] next = endpoint.refresh(null)

        then:
        next.contains('deferred.value')
        events.size() == 1
        events[0].source.containsKey('deferred.value')

        cleanup:
        release.countDown()
        context.close()
    }
}

class RecordingListener implements ApplicationEventListener<RefreshEvent> {
    private final List<RefreshEvent> events

    RecordingListener(List<RefreshEvent> events) {
        this.events = events
    }

    @Override
    void onApplicationEvent(RefreshEvent event) {
        events.add(event)
    }
}
