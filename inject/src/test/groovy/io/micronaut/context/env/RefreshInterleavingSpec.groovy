package io.micronaut.context.env

import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextBuilder
import io.micronaut.context.ApplicationContextConfiguration
import io.micronaut.core.order.Ordered
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Adds, removes, stops and refreshes that overlap at one given point. The threads are parked there,
 * and every wait is bounded.
 */
@Issue('https://github.com/micronaut-projects/micronaut-core/issues/14161')
@Timeout(60)
class RefreshInterleavingSpec extends Specification {

    static final int WAIT_SECONDS = 10

    void "an add of an instance that was removed and is being added again does not publish the values it read before"() {
        given: "a property source whose first two reads are parked once they have the values"
        Map<String, Object> data = ['app.value': 'old']
        List<Park> parks = [new Park(), new Park()]
        AtomicInteger reads = new AtomicInteger()
        PropertySource source = new TestSource('s', 0) {
            @Override
            Object get(String key) {
                Object value = data.get(key)
                int read = reads.getAndIncrement()
                if (read < parks.size()) {
                    parks[read].pass()
                }
                return value
            }

            @Override
            Iterator<String> iterator() { ['app.value'].iterator() }
        }
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.start()

        when: "the first add is parked, the source is removed, changed and added again, and the first add ends first"
        Worker first = new Worker('first', { env.addPropertySource(source) })
        parks[0].awaitReached()
        env.removePropertySource(source)
        data.put('app.value', 'new')
        Worker second = new Worker('second', { env.addPropertySource(source) })
        parks[1].awaitReached()
        parks[0].release.countDown()
        first.finish()
        String afterFirst = env.getProperty('app.value', String).orElse(null)
        parks[1].release.countDown()
        second.finish()

        then:
        afterFirst == null
        env.getProperty('app.value', String).get() == 'new'

        cleanup:
        parks*.release*.countDown()
        env.stop()
    }

    void "a refresh that a close overtakes in a locator calls no further locator, and closes the one that loads afterwards"() {
        given:
        Park park = new Park()
        TestLocator loading = new TestLocator(park)
        TestLocator next = new TestLocator(new Park())
        DefaultEnvironment env = new DefaultEnvironment(builder()
                .propertySourcesLocator(loading)
                .propertySourcesLocator(next) as ApplicationContextConfiguration)
        env.start()
        int nextLoads = next.loads.get()

        when:
        loading.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        env.close()
        int closedWhileLoading = loading.closes.get()
        park.release.countDown()
        refresher.finish()

        then:
        closedWhileLoading == 0
        loading.closes.get() == 1
        next.closes.get() == 1
        next.loads.get() == nextLoads

        cleanup:
        park.release.countDown()
    }

    void "a property source added by the code of a late add, and then #change, does not come back when the refresh publishes"() {
        given:
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(gate(park))
        env.start()
        PropertySource child = PropertySource.of('child', ['child.value': 'child', 'child.other': 'child'])
        PropertySource parent = new TestSource('parent', 0) {
            @Override
            Object get(String key) {
                env.addPropertySource(child)
                return 'parent'
            }

            @Override
            Iterator<String> iterator() { ['parent.value'].iterator() }
        }

        when:
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        env.addPropertySource(parent)
        if (change == 'removed') {
            env.removePropertySource(child)
        } else {
            env.addPropertySource(PropertySource.of('child', ['child.value': 'replaced']))
        }
        park.release.countDown()
        refresher.finish()

        then:
        env.getProperty('parent.value', String).get() == 'parent'
        env.getProperty('child.value', String).orElse(null) == expected
        !env.containsProperty('child.other')

        cleanup:
        park.release.countDown()
        env.stop()

        where:
        change     | expected
        'removed'  | null
        'replaced' | 'replaced'
    }

    void "a refresh that publishes a late add does not read the lists and maps of its property source"() {
        given:
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(gate(park))
        env.start()
        Set<String> readers = Collections.synchronizedSet(new HashSet<String>())
        List<String> lazy = new AbstractList<String>() {
            @Override
            String get(int index) {
                readers.add(Thread.currentThread().name)
                return 'item'
            }

            @Override
            int size() {
                readers.add(Thread.currentThread().name)
                return 1
            }
        }

        when:
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        env.addPropertySource(PropertySource.of('late', ['app.items': lazy, 'app.nested': [inner: lazy]]))
        park.release.countDown()
        refresher.finish()

        then:
        !readers.contains('refresher')
        env.getProperty('app.items', List).get() == ['item']
        env.getProperty('app.items[0]', String).get() == 'item'
        env.getProperty('app.nested.inner[0]', String).get() == 'item'

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "a property source that a locator adds and returns is read once by a refresh"() {
        given:
        AtomicInteger reads = new AtomicInteger()
        PropertySource source = new TestSource('both', 0) {
            @Override
            Object get(String key) { "read ${reads.incrementAndGet()}".toString() }

            @Override
            Iterator<String> iterator() { ['app.value'].iterator() }
        }
        DefaultEnvironment env = new DefaultEnvironment(builder()
                .propertySourcesLocator({ Environment e ->
                    e.addPropertySource(source)
                    [source]
                } as PropertySourcesLocator) as ApplicationContextConfiguration)

        when:
        env.start()

        then:
        reads.get() == 1
        env.getProperty('app.value', String).get() == 'read 1'

        when:
        env.refresh()

        then:
        reads.get() == 2
        env.getProperty('app.value', String).get() == 'read 2'

        cleanup:
        env.stop()
    }

    void "a refreshAndDiff that reads twice reports null for a property that had no value before the first read"() {
        given:
        Map<String, Object> data = ['app.value': null]
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(park))
        env.start()
        Map<String, Object> diff = null

        when: "the value is A when the first read takes it, and B when the read that another refresh asks for does"
        data.put('app.value', 'A')
        park.armed = true
        Worker refresher = new Worker('refresher', { diff = env.refreshAndDiff() })
        park.awaitReached()
        data.put('app.value', 'B')
        env.refresh()
        park.release.countDown()
        refresher.finish()

        then:
        env.getProperty('app.value', String).get() == 'B'
        diff.containsKey('app.value')
        diff.get('app.value') == null

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "the next refreshAndDiff reports the change of one that could not wait for a plain refresh"() {
        given:
        Map<String, Object> data = ['app.value': 'a', 'app.other': 'x']
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(park))
        env.start()

        when:
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        data.put('app.value', 'b')
        Map<String, Object> deferred = env.refreshAndDiff()
        park.release.countDown()
        refresher.finish()

        then:
        deferred == [:]
        env.getProperty('app.value', String).get() == 'b'

        when: "that property changes again, and another one"
        data.put('app.value', 'c')
        data.put('app.other', 'y')

        then: "each is reported once, with the value it had before its first change"
        env.refreshAndDiff() == ['app.value': 'a', 'app.other': 'x']
        env.refreshAndDiff() == [:]

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "the next refreshAndDiff reports the change of one that could not wait, also if the refresh in progress read that change itself"() {
        given: "a refresh that parks before it reads the values"
        Map<String, Object> data = ['app.value': 'a']
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(park, Ordered.HIGHEST_PRECEDENCE))
        env.start()

        when:
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        data.put('app.value', 'b')
        Map<String, Object> deferred = env.refreshAndDiff()
        park.release.countDown()
        refresher.finish()

        then:
        deferred == [:]
        env.getProperty('app.value', String).get() == 'b'
        env.refreshAndDiff() == ['app.value': 'a']
        env.refreshAndDiff() == [:]

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "a deferred change is reported together with a later one of the same property, also if another refreshAndDiff ends first"() {
        given:
        Park reading = new Park()
        Park comparing = new Park()
        Map<String, Object> data = ['app.value': new Compared('a', comparing)]
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(reading))
        env.start()

        and: "a change from a to b that no caller was told about"
        reading.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        reading.awaitReached()
        data.put('app.value', new Compared('b', comparing))
        assert env.refreshAndDiff() == [:]
        reading.release.countDown()
        refresher.finish()

        when: "the caller that changes b to c is parked while it compares, and another call comes and ends"
        data.put('app.value', new Compared('c', comparing))
        comparing.armed = true
        Map<String, Object> firstDiff = null
        Worker first = new Worker('first', { firstDiff = env.refreshAndDiff() })
        comparing.awaitReached()
        Map<String, Object> secondDiff = env.refreshAndDiff()
        comparing.release.countDown()
        first.finish()

        then:
        firstDiff.get('app.value').toString() == 'a'
        secondDiff == [:]

        cleanup:
        reading.release.countDown()
        comparing.release.countDown()
        env.stop()
    }

    void "a refreshAndDiff that fails leaves a deferred change to the next one"() {
        given:
        Map<String, Object> data = ['app.value': 'a']
        Park park = new Park()
        boolean fails = false
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(park))
        env.addPropertySource(new TestSource('failing', 0) {
            @Override
            Object get(String key) { null }

            @Override
            Iterator<String> iterator() {
                if (fails) {
                    throw new IllegalStateException('cannot read')
                }
                return Collections.emptyIterator()
            }
        })
        env.start()
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        data.put('app.value', 'b')
        assert env.refreshAndDiff() == [:]
        park.release.countDown()
        refresher.finish()

        when:
        fails = true
        env.refreshAndDiff()

        then:
        thrown(IllegalStateException)

        when:
        fails = false

        then:
        env.refreshAndDiff() == ['app.value': 'a']

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "a deferred change is reported as it was made, whatever is added before the next refreshAndDiff"() {
        given:
        Map<String, Object> data = ['app.value': 'a']
        Park park = new Park()
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate(park))
        env.start()
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        data.put('app.value', 'b')
        assert env.refreshAndDiff() == [:]
        park.release.countDown()
        refresher.finish()

        when: "the value is put back and another property added, by an add that no refresh reports"
        env.addPropertySource(PropertySource.of('added', ['app.value': 'a', 'unrelated': 'x'], 10))

        then:
        env.refreshAndDiff() == ['app.value': 'a']

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "refreshAndDiff reports a property whose values cannot be compared as changed, and every other change with it"() {
        given:
        AtomicInteger failures = new AtomicInteger()
        Map<String, Object> data = ['app.value': new FailingEquals('a', failures), 'app.other': 'x']
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.start()

        when:
        data.put('app.value', new FailingEquals('b', failures))
        data.put('app.other', 'y')
        failures.set(1)
        Map<String, Object> diff = env.refreshAndDiff()

        then:
        diff.keySet() == ['app.value', 'app.other'] as Set
        diff.get('app.value').toString() == 'a'
        diff.get('app.other') == 'x'
        env.refreshAndDiff() == [:]

        cleanup:
        env.stop()
    }

    void "a property that a slow refresh changes and changes back is reported with its first value, and no published state is kept for it"() {
        given:
        Map<String, Object> data = ['app.value': 'a']
        int passes = 20
        List<Park> parks = (0..<passes).collect { new Park() }
        AtomicInteger reads = new AtomicInteger(-1)
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(new TestSource('gate', Ordered.LOWEST_PRECEDENCE) {
            @Override
            Object get(String key) { null }

            @Override
            Iterator<String> iterator() {
                int read = reads.getAndIncrement()
                if (read >= 0 && read < parks.size()) {
                    parks[read].pass()
                }
                return Collections.emptyIterator()
            }
        })
        env.start()

        when: "each pass of a plain refresh is asked for one more, and the value alternates"
        Worker refresher = new Worker('refresher', { env.refresh() })
        parks[0].awaitReached()
        data.put('app.value', 'b')
        assert env.refreshAndDiff() == [:]
        for (int i = 1; i < passes; i++) {
            parks[i - 1].release.countDown()
            parks[i].awaitReached()
            data.put('app.value', i % 2 == 0 ? 'b' : 'a')
            // an interrupted thread asks for one more read without waiting
            Thread.currentThread().interrupt()
            env.refresh()
            Thread.interrupted()
        }
        Map<String, Object> kept = new LinkedHashMap<>(env.@currentRun.unreported)
        parks.last().release.countDown()
        refresher.finish()

        then:
        kept == ['app.value': 'a']
        env.getProperty('app.value', String).get() == 'a'
        env.refreshAndDiff() == ['app.value': 'a']
        env.refreshAndDiff() == [:]

        cleanup:
        parks*.release*.countDown()
        env.stop()
    }

    void "refreshAndDiff gives the value of the only property with an initial letter when it is added and removed"() {
        given:
        Map<String, Object> data = ['app.value': 'a']
        PropertySource source = new TestSource('data', 0) {
            @Override
            Object get(String key) { data.get(key) }

            @Override
            Iterator<String> iterator() { new ArrayList<>(data.keySet()).iterator() }
        }
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(source)
        env.start()

        when:
        data.put('zebra.value', 'z')

        then:
        env.refreshAndDiff() == ['zebra.value': 'z']

        when:
        data.remove('zebra.value')

        then:
        env.refreshAndDiff() == ['zebra.value': 'z']

        cleanup:
        env.stop()
    }

    void "a close while a locator loads does not close it before what it returned is read"() {
        given:
        Park park = new Park()
        AtomicInteger readsAfterClose = new AtomicInteger()
        PropertySourcesLocator locator = new TestLocator(park) {
            @Override
            Collection<PropertySource> load(Environment environment) {
                super.load(environment)
                AtomicInteger closes = this.closes
                return new AbstractList<PropertySource>() {
                    @Override
                    PropertySource get(int index) {
                        check()
                        return PropertySource.of('located', ['app.value': 'a'])
                    }

                    @Override
                    int size() {
                        check()
                        return 1
                    }

                    private void check() {
                        if (closes.get() > 0) {
                            readsAfterClose.incrementAndGet()
                        }
                    }
                }
            }
        }
        DefaultEnvironment env = new DefaultEnvironment(builder().propertySourcesLocator(locator) as ApplicationContextConfiguration)
        env.start()

        when:
        locator.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        env.close()
        park.release.countDown()
        refresher.finish()

        then:
        locator.closes.get() == 1
        readsAfterClose.get() == 0

        cleanup:
        park.release.countDown()
    }

    void "a refresh reads a list once, and publishes what it held then, also with a late add"() {
        given:
        Park park = new Park()
        AtomicInteger reads = new AtomicInteger()
        List<String> lazy = new AbstractList<String>() {
            @Override
            String get(int index) { "read ${reads.incrementAndGet()}".toString() }

            @Override
            int size() { 1 }
        }
        DefaultEnvironment env = new DefaultEnvironment(builder() as ApplicationContextConfiguration)
        env.addPropertySource(PropertySource.of('data', ['app.items': lazy]))
        env.addPropertySource(gate(park))
        env.start()
        int before = reads.get()

        when:
        park.armed = true
        Worker refresher = new Worker('refresher', { env.refresh() })
        park.awaitReached()
        int processed = reads.get()
        env.addPropertySource(PropertySource.of('late', ['late.key': 'late']))
        park.release.countDown()
        refresher.finish()

        then:
        processed == before + 1
        reads.get() == processed
        env.getProperty('app.items[0]', String).get() == "read $processed".toString()

        cleanup:
        park.release.countDown()
        env.stop()
    }

    void "a refresh that drops what was added in place of a source it loads does not keep hold of it"() {
        given:
        DefaultEnvironment env = new DefaultEnvironment(ApplicationContext.builder()
                .environments('test').deduceEnvironment(false) as ApplicationContextConfiguration)
        env.start()
        PropertySource added = PropertySource.of(EnvironmentPropertySource.NAME, ['app.value': 'added'])

        when:
        env.addPropertySource(added)

        then:
        env.@adds.values()*.source.any { it.is(added) }

        when:
        env.refresh()

        then:
        !env.propertySources.any { it.is(added) }
        env.@adds.isEmpty()

        cleanup:
        env.stop()
    }

    private static ApplicationContextBuilder builder() {
        ApplicationContext.builder()
                .environments('test')
                .deduceEnvironment(false)
                .enableDefaultPropertySources(false)
    }

    /**
     * A property source without properties, processed last by default, that parks the thread that reads it once armed.
     */
    private static PropertySource gate(Park park, int order = Ordered.LOWEST_PRECEDENCE) {
        new TestSource('gate', order) {
            @Override
            Object get(String key) { null }

            @Override
            Iterator<String> iterator() {
                if (park.armed) {
                    park.armed = false
                    park.pass()
                }
                return Collections.emptyIterator()
            }
        }
    }

    /**
     * A value that parks the thread that compares it, once armed.
     */
    static class Compared {
        private final String value
        private final Park park

        Compared(String value, Park park) {
            this.value = value
            this.park = park
        }

        @Override
        boolean equals(Object other) {
            if (park.armed) {
                park.armed = false
                park.pass()
            }
            return other instanceof Compared && other.value == value
        }

        @Override
        int hashCode() { value.hashCode() }

        @Override
        String toString() { value }
    }

    /**
     * A value whose comparison fails as often as it is told to.
     */
    static class FailingEquals {
        private final String value
        private final AtomicInteger failures

        FailingEquals(String value, AtomicInteger failures) {
            this.value = value
            this.failures = failures
        }

        @Override
        boolean equals(Object other) {
            if (failures.get() > 0) {
                failures.decrementAndGet()
                throw new IllegalStateException('cannot compare')
            }
            return other instanceof FailingEquals && other.value == value
        }

        @Override
        int hashCode() { value.hashCode() }

        @Override
        String toString() { value }
    }

    static abstract class TestSource implements PropertySource {
        private final String sourceName
        private final int sourceOrder

        TestSource(String sourceName, int sourceOrder) {
            this.sourceName = sourceName
            this.sourceOrder = sourceOrder
        }

        @Override
        String getName() { this.@sourceName }

        @Override
        int getOrder() { this.@sourceOrder }
    }

    static class TestLocator implements PropertySourcesLocator, Closeable {
        final AtomicInteger loads = new AtomicInteger()
        final AtomicInteger closes = new AtomicInteger()
        final Park park
        volatile boolean armed

        TestLocator(Park park) {
            this.park = park
        }

        @Override
        Collection<PropertySource> load(Environment environment) {
            loads.incrementAndGet()
            if (armed) {
                park.pass()
            }
            return []
        }

        @Override
        void close() {
            closes.incrementAndGet()
        }
    }

    static class Park {
        final CountDownLatch reached = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)
        volatile boolean armed

        void pass() {
            reached.countDown()
            if (!release.await(RefreshInterleavingSpec.WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException('the parked thread was never released')
            }
        }

        void awaitReached() {
            assert reached.await(RefreshInterleavingSpec.WAIT_SECONDS, TimeUnit.SECONDS)
        }
    }

    /**
     * Runs work on another thread, whose failure {@link #finish()} throws.
     */
    static class Worker {
        private final Thread thread
        private volatile Throwable failure

        Worker(String name, Closure<?> work) {
            thread = new Thread({
                try {
                    work()
                } catch (Throwable t) {
                    failure = t
                }
            }, name)
            thread.daemon = true
            thread.start()
        }

        void finish() {
            thread.join(RefreshInterleavingSpec.WAIT_SECONDS * 1000L)
            assert !thread.alive
            if (failure != null) {
                throw failure
            }
        }
    }
}
