package io.micronaut.context.env

import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.ApplicationContextConfiguration
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A refresh made while the environment starts, by another thread or by code that the start runs.
 * It publishes all the properties, and the start leaves them as they are.
 */
@Issue('https://github.com/micronaut-projects/micronaut-core/issues/14139')
@Timeout(60)
class RefreshDuringStartSpec extends Specification {

    static final int WAIT_SECONDS = 10

    void "#refresh on another thread while a start processes the property sources publishes all of them"() {
        given:
        Map<String, Object> values = ['app.value': 'a']
        Source data = new Source('data', values, 0)
        Gate gate = new Gate()
        Source later = new Source('later', ['later.key': 'later'], 10) {
            @Override
            PropertySource.PropertyConvention getConvention() {
                gate.pass()
                return super.getConvention()
            }
        }
        DefaultEnvironment env = environmentWith([], data, later)

        when: "the start has processed data and parks before later"
        gate.armed.set(true)
        Call starting = new Call({ env.start() })
        assert gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)
        values.put('app.value', 'b')
        Object returned = null
        Call refreshing = new Call({ returned = call(env) })
        refreshing.join()

        then: "a difference holds what changed since the start, which had read data"
        !(returned instanceof Map) || returned.keySet() == ['app.value', 'later.key'] as Set
        env.getProperty('app.value', String).orElse(null) == 'b'
        env.getProperty('later.key', String).orElse(null) == 'later'

        when: "a property source is added before the start ends"
        env.addPropertySource(new Source('added', ['added.key': 'added'], 20))

        then: "it is processed at once, as the start no longer reads for it"
        env.getProperty('added.key', String).orElse(null) == 'added'

        when:
        gate.release.countDown()
        starting.join()

        then:
        env.running
        env.getProperty('app.value', String).orElse(null) == 'b'
        env.getProperty('later.key', String).orElse(null) == 'later'
        env.getProperty('added.key', String).orElse(null) == 'added'

        cleanup:
        gate.release.countDown()
        env.stop()

        where:
        refresh            | call
        'refresh()'        | { DefaultEnvironment e -> e.refresh() }
        'refreshAndDiff()' | { DefaultEnvironment e -> e.refreshAndDiff() }
    }

    void "a refresh on another thread while a #kind locator loads for a start is not overwritten by what the start had loaded"() {
        given:
        Gate gate = new Gate()
        AtomicInteger version = new AtomicInteger(1)
        Closure<Collection<PropertySource>> load = { Environment e ->
            Collection<PropertySource> loaded = [new Source('located', ['located.version': version.get()], 5)]
            gate.pass()
            return loaded
        }
        PropertySourcesLocator locator = bootstrap ? new BootstrapLocator(load) : new Locator(load)
        DefaultEnvironment env = environmentWith([locator], new Source('data', ['app.value': 'a'], 0))

        when: "the start holds version 1 and parks, and a refresh loads version 2"
        gate.armed.set(true)
        Call starting = new Call({ env.start() })
        assert gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)
        version.set(2)
        Call refreshing = new Call({ env.refresh() })
        refreshing.join()

        then:
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('located.version', Integer).orElse(null) == 2

        when:
        gate.release.countDown()
        starting.join()

        then:
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('located.version', Integer).orElse(null) == 2

        when: "the property sources that the refresh loaded are loaded again by the next one"
        version.set(3)
        env.refresh()

        then:
        env.getProperty('located.version', Integer).orElse(null) == 3

        cleanup:
        gate.release.countDown()
        env.stop()

        where:
        kind        | bootstrap
        'plain'     | false
        'bootstrap' | true
    }

    void "a refresh while a start loads drops the default property sources that the start registered"() {
        given:
        String key = 'refresh.during.start.value'
        System.setProperty(key, 'one')
        Gate gate = new Gate()
        DefaultEnvironment env = environmentWith([new Locator({ gate.pass(); [] })], true)

        when: "the start has registered the system properties and parks in the locator"
        gate.armed.set(true)
        Call starting = new Call({ env.start() })
        assert gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)
        PropertySource registered = systemProperties(env)
        Call refreshing = new Call({ env.refresh() })
        refreshing.join()
        gate.release.countDown()
        starting.join()

        then:
        registered != null
        !systemProperties(env).is(registered)
        env.getProperty(key, String).orElse(null) == 'one'
        !env.configurationFiles.empty

        when:
        PropertySource refreshed = systemProperties(env)
        System.setProperty(key, 'two')
        env.refresh()

        then:
        !systemProperties(env).is(refreshed)
        env.getProperty(key, String).orElse(null) == 'two'

        cleanup:
        gate.release.countDown()
        System.clearProperty(key)
        env.stop()
    }

    void "a property source that refreshes the environment #times it is read by a start leaves all the properties"() {
        given:
        AtomicBoolean refreshed = new AtomicBoolean()
        DefaultEnvironment env = environmentWith([], new Source('data', ['app.value': 'a'], 0))
        boolean always = everyTime
        env.addPropertySource(new Source('refreshing', new LinkedHashMap<>(['own.first': '1', 'own.trigger': '2', 'app.last': 'refreshing']), 5) {
            @Override
            Object get(String key) {
                if (key == 'own.trigger' && (refreshed.compareAndSet(false, true) || always)) {
                    env.refresh()
                }
                return super.get(key)
            }
        })
        env.addPropertySource(new Source('later', ['app.last': 'later'], 10))

        when:
        env.start()

        then: "in their order"
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('own.first', String).orElse(null) == '1'
        env.getProperty('own.trigger', String).orElse(null) == '2'
        env.getProperty('app.last', String).orElse(null) == 'later'

        when:
        env.refresh()

        then:
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('own.first', String).orElse(null) == '1'
        env.getProperty('app.last', String).orElse(null) == 'later'

        cleanup:
        env.stop()

        where:
        times            | everyTime
        'the first time' | false
        'every time'     | true
    }

    void "a locator that refreshes the environment #times it loads for a start leaves all the properties"() {
        given:
        AtomicBoolean refreshed = new AtomicBoolean()
        boolean always = everyTime
        DefaultEnvironment env = environmentWith([new Locator({ Environment e ->
            if (refreshed.compareAndSet(false, true) || always) {
                e.refresh()
            }
            [new Source('located', ['located.key': 'located'], 5)]
        })], new Source('data', ['app.value': 'a'], 0))

        when:
        env.start()

        then:
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('located.key', String).orElse(null) == 'located'

        cleanup:
        env.stop()

        where:
        times            | everyTime
        'the first time' | false
        'every time'     | true
    }

    void "a property source added by one that has refreshed the environment during a start is kept"() {
        given:
        AtomicBoolean refreshed = new AtomicBoolean()
        DefaultEnvironment env = environmentWith([], new Source('data', ['app.value': 'a'], 0))
        env.addPropertySource(new Source('refreshing', ['own.key': 'own'], 5) {
            @Override
            Object get(String key) {
                if (refreshed.compareAndSet(false, true)) {
                    env.refresh()
                    env.addPropertySource(new Source('added', ['added.first': '1', 'added.second': '2'], 20))
                }
                return super.get(key)
            }
        })

        when:
        env.start()

        then:
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('own.key', String).orElse(null) == 'own'
        env.getProperty('added.first', String).orElse(null) == '1'
        env.getProperty('added.second', String).orElse(null) == '2'

        cleanup:
        env.stop()
    }

    void "a start goes on when a refresh made meanwhile fails"() {
        given:
        Gate gate = new Gate()
        AtomicBoolean failing = new AtomicBoolean()
        Source later = new Source('later', ['later.key': 'later'], 10) {
            @Override
            PropertySource.PropertyConvention getConvention() {
                gate.pass()
                if (failing.get()) {
                    throw new IllegalStateException('cannot read later')
                }
                return super.getConvention()
            }
        }
        DefaultEnvironment env = environmentWith([], new Source('data', ['app.value': 'a'], 0), later)

        when:
        gate.armed.set(true)
        Call starting = new Call({ env.start() })
        assert gate.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)
        failing.set(true)
        Call refreshing = new Call({ env.refresh() })
        refreshing.thread.join(WAIT_SECONDS * 1000L)
        failing.set(false)
        gate.release.countDown()
        starting.join()

        then:
        refreshing.failure instanceof IllegalStateException
        env.getProperty('app.value', String).orElse(null) == 'a'
        env.getProperty('later.key', String).orElse(null) == 'later'

        when: "the start has ended its read"
        env.addPropertySource(new Source('added', ['added.key': 'added'], 20))

        then:
        env.getProperty('added.key', String).orElse(null) == 'added'

        cleanup:
        gate.release.countDown()
        env.stop()
    }

    private static PropertySource systemProperties(DefaultEnvironment env) {
        return env.propertySources.find { it.name == SystemPropertiesPropertySource.NAME }
    }

    private static DefaultEnvironment environmentWith(List<PropertySourcesLocator> locators, boolean defaults = false, PropertySource... propertySources) {
        ApplicationContextBuilder builder = ApplicationContext.builder()
                .environments('test')
                .deduceEnvironment(false)
                .enableDefaultPropertySources(defaults)
        locators.each { builder.propertySourcesLocator(it) }
        DefaultEnvironment env = new DefaultEnvironment(builder as ApplicationContextConfiguration)
        propertySources.each { env.addPropertySource(it) }
        return env
    }

    /**
     * Work run on a thread of its own, with its failure.
     */
    static class Call {
        final Thread thread
        volatile Throwable failure

        Call(Closure<?> work) {
            thread = new Thread({
                try {
                    work.call()
                } catch (Throwable t) {
                    failure = t
                }
            }, 'call')
            thread.daemon = true
            thread.start()
        }

        void join() {
            thread.join(WAIT_SECONDS * 1000L)
            assert !thread.alive
            assert failure == null
        }
    }

    /**
     * Once armed, parks the first thread that passes.
     */
    static class Gate {
        final AtomicBoolean armed = new AtomicBoolean()
        final CountDownLatch reached = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        void pass() {
            if (armed.compareAndSet(true, false)) {
                reached.countDown()
                release.await(WAIT_SECONDS, TimeUnit.SECONDS)
            }
        }
    }

    static class Source implements PropertySource {
        private final String name
        private final Map<String, Object> values
        private final int order

        Source(String name, Map<String, Object> values, int order) {
            this.name = name
            this.values = values
            this.order = order
        }

        @Override
        String getName() { name }

        @Override
        int getOrder() { order }

        @Override
        Object get(String key) { values.get(key) }

        @Override
        Iterator<String> iterator() { values.keySet().iterator() }

        @Override
        PropertySource.PropertyConvention getConvention() { PropertySource.PropertyConvention.JAVA_PROPERTIES }
    }

    static class Locator implements PropertySourcesLocator {
        private final Closure<Collection<PropertySource>> load

        Locator(Closure<Collection<PropertySource>> load) {
            this.load = load
        }

        @Override
        Collection<PropertySource> load(Environment environment) { load.call(environment) }
    }

    static class BootstrapLocator extends Locator implements BootstrapLocatorMarker {
        BootstrapLocator(Closure<Collection<PropertySource>> load) {
            super(load)
        }
    }
}
