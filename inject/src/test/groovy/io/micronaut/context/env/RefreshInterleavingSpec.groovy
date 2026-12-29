package io.micronaut.context.env

import io.micronaut.context.env.RefreshTestSupport.Gate
import io.micronaut.context.env.RefreshTestSupport.NeedsLock
import io.micronaut.core.order.Ordered
import spock.lang.Specification
import spock.lang.Timeout

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

import static io.micronaut.context.env.RefreshTestSupport.WAIT_SECONDS
import static io.micronaut.context.env.RefreshTestSupport.daemon
import static io.micronaut.context.env.RefreshTestSupport.parkIn
import static io.micronaut.context.env.RefreshTestSupport.release
import static io.micronaut.context.env.RefreshTestSupport.withoutDefaultPropertySources

/**
 * Calls that overlap a refresh of another thread, or that an override of refresh() makes itself. The
 * threads are parked at fixed points, and every wait is bounded.
 */
@Timeout(60)
class RefreshInterleavingSpec extends Specification {

    void "after a refresh, a stop and a refresh from another thread during a refresh, the environment runs"() {
        given:
        Map<String, Object> data = ['app.value': 'a']
        Gate gate = new Gate()
        DefaultEnvironment env = new DefaultEnvironment(withoutDefaultPropertySources())
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate)
        env.start()

        when: "the last refresh is asked for once the read made once more is already taken by the first"
        Thread refresher = parkIn(gate) { env.refresh() }
        data.put('app.value', 'b')
        Thread caller = daemon('caller') {
            env.refresh()
            env.stop()
            env.refresh()
        }
        caller.join(WAIT_SECONDS * 1000L)
        boolean returnedWhileParked = !caller.alive
        release(gate, refresher)

        then:
        returnedWhileParked
        env.running
        env.getProperty('app.value', String).get() == 'b'

        cleanup:
        gate.release.countDown()
        env.stop()
    }

    void "a stop from a thread that holds a lock which a refresh needs does not wait for it, when the refresh is made by a property source that is #how"() {
        given: "a property source that refreshes the environment once, and one that then needs a lock"
        ReentrantLock appLock = new ReentrantLock()
        NeedsLock needsLock = new NeedsLock(appLock)
        DefaultEnvironment env = new DefaultEnvironment(withoutDefaultPropertySources())
        Map<String, Object> data = ['app.value': 'a']
        RefreshesOnce refreshing = new RefreshesOnce(env, needsLock, data)
        env.addPropertySource(new MapPropertySource('data', data) {
            // read before the property source that changes it
            @Override
            int getOrder() { Ordered.HIGHEST_PRECEDENCE }
        })
        env.addPropertySource(needsLock)
        if (started) {
            env.start()
        } else {
            env.addPropertySource(refreshing)
        }
        CountDownLatch locked = new CountDownLatch(1)
        boolean waitedWhenStopReturned = false
        Thread refresher = null
        Thread stopper = daemon('stopper') {
            appLock.lock()
            try {
                locked.countDown()
                if (needsLock.entered.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    env.stop()
                    waitedWhenStopReturned = refresher.alive && !needsLock.gotLock.get()
                }
            } finally {
                appLock.unlock()
            }
        }
        assert locked.await(WAIT_SECONDS, TimeUnit.SECONDS)

        when:
        refresher = started
                ? new Thread({ env.addPropertySource(refreshing) })
                : new Thread({ env.start() })
        refresher.daemon = true
        refresher.start()
        stopper.join(2 * WAIT_SECONDS * 1000L)
        refresher.join(2 * WAIT_SECONDS * 1000L)

        then: "the stop returned while the refresh waited for the lock, which the refresh then got"
        !stopper.alive
        !refresher.alive
        needsLock.gotLock.get()
        waitedWhenStopReturned

        and: "the stop is carried out, and what the refresh read before it is not published"
        !env.running
        env.getProperty('app.value', String).orElse(null) == 'a'

        and: "the environment is of use after it"
        env.start().running
        env.getProperty('app.value', String).get() == 'b'
        env.addPropertySource(PropertySource.of('after', ['after.key': 'after'])).getProperty('after.key', String).get() == 'after'

        cleanup:
        env.stop()

        where:
        started | how
        true    | 'added'
        false   | 'read by a start'
    }

    void "a property source added while a refresh reads, after it took the registered ones, is applied"() {
        given:
        Gate gate = new Gate()
        DefaultEnvironment env = new DefaultEnvironment(withoutDefaultPropertySources())
        env.addPropertySource(PropertySource.of('data', ['app.value': 'a']))
        env.addPropertySource(gate)
        env.start()

        when:
        Thread refresher = parkIn(gate) { env.refresh() }
        Thread adder = daemon('adder') { env.addPropertySource(PropertySource.of('late', ['late.key': 'late'])) }
        adder.join(WAIT_SECONDS * 1000L)
        boolean returnedWhileParked = !adder.alive
        release(gate, refresher)

        then:
        returnedWhileParked
        env.getProperty('app.value', String).get() == 'a'
        env.getProperty('late.key', String).orElse(null) == 'late'

        cleanup:
        gate.release.countDown()
        env.stop()
    }

    void "a property source added while a refresh reads is applied when the refresh ends before the add looks for it"() {
        given:
        Gate gate = new Gate()
        LooksLateEnvironment env = new LooksLateEnvironment()
        env.addPropertySource(gate)
        env.start()

        when: "the add has seen that the property sources are read, and looks for the refresh once it has ended"
        Thread refresher = parkIn(gate) { env.refresh() }
        Thread adder = parkIn(env.looking) { env.addPropertySource(PropertySource.of('late', ['late.key': 'late'])) }
        release(gate, refresher)
        release(env.looking, adder)

        then:
        env.getProperty('late.key', String).orElse(null) == 'late'

        cleanup:
        gate.release.countDown()
        env.looking.release.countDown()
        env.stop()
    }

    void "what a refreshAndDiff took over and changed is reported by the next one, once, when an override of refresh fails after super.refresh()"() {
        given:
        Map<String, Object> data = ['first.value': 'a', 'second.value': 'x']
        Gate gate = new Gate()
        boolean failing = false
        OverridingEnvironment env = new OverridingEnvironment({ e ->
            e.superRefresh()
            if (failing) {
                throw new IllegalStateException('failed after super.refresh()')
            }
        })
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate)
        env.start()

        and: "a refreshAndDiff gave up waiting for a plain refresh, so its change is kept"
        Thread refresher = parkIn(gate) { env.refresh() }
        data.put('first.value', 'b')
        Map<String, Object> deferred = null
        Thread caller = daemon('caller') { deferred = env.refreshAndDiff() }
        caller.join(WAIT_SECONDS * 1000L)
        assert !caller.alive
        release(gate, refresher)
        assert deferred == [:]

        when:
        data.put('second.value', 'y')
        failing = true
        env.refreshAndDiff()

        then:
        thrown(IllegalStateException)

        when:
        failing = false
        Map<String, Object> next = env.refreshAndDiff()

        then:
        next == ['first.value': 'a', 'second.value': 'x']
        env.refreshAndDiff() == [:]

        cleanup:
        gate.release.countDown()
        env.stop()
    }

    void "the next refreshAndDiff reports the first value when two overlapping ones have published and fail, the #failsFirst one first"() {
        given: "an override of refresh() that is parked once it has published, and then fails"
        Map<String, Object> data = ['app.value': 'a']
        Map<Thread, RefreshTestSupport.Parking> parked = new ConcurrentHashMap<>()
        OverridingEnvironment env = new OverridingEnvironment({ e ->
            e.superRefresh()
            RefreshTestSupport.Parking parking = parked.get(Thread.currentThread())
            if (parking != null) {
                parking.pass()
                throw new IllegalStateException('failed after super.refresh()')
            }
        })
        env.addPropertySource(new MapPropertySource('data', data))
        env.start()
        List<Throwable> failures = Collections.synchronizedList([])
        Closure<?> failing = { RefreshTestSupport.Parking parking ->
            parked.put(Thread.currentThread(), parking)
            try {
                env.refreshAndDiff()
            } catch (IllegalStateException e) {
                failures.add(e)
            }
        }
        RefreshTestSupport.Parking first = new RefreshTestSupport.Parking()
        RefreshTestSupport.Parking second = new RefreshTestSupport.Parking()

        when: "one publishes a to b, the other b to c, and both then fail"
        data.put('app.value', 'b')
        Thread firstCaller = parkIn(first) { failing(first) }
        data.put('app.value', 'c')
        Thread secondCaller = parkIn(second) { failing(second) }
        if (failsFirst == 'earlier') {
            release(first, firstCaller)
            release(second, secondCaller)
        } else {
            release(second, secondCaller)
            release(first, firstCaller)
        }

        then:
        failures.size() == 2
        env.getProperty('app.value', String).get() == 'c'
        env.refreshAndDiff() == ['app.value': 'a']
        env.refreshAndDiff() == [:]

        cleanup:
        first.release.countDown()
        second.release.countDown()
        env.stop()

        where:
        failsFirst << ['earlier', 'later']
    }

    void "the next refreshAndDiff reports a property as the first of two failed ones changed it, when the other began earlier and changed it later"() {
        given: "an override of refresh() that is parked once it has refreshed, then can add a property source, and fails"
        Map<String, Object> data = ['app.same': 'same']
        Map<Thread, PropertySource> added = new ConcurrentHashMap<>()
        RefreshTestSupport.Parking parking = new RefreshTestSupport.Parking()
        boolean failing = true
        OverridingEnvironment env = new OverridingEnvironment({ e ->
            e.superRefresh()
            PropertySource extra = added.get(Thread.currentThread())
            if (extra != null) {
                parking.pass()
                e.addPropertySource(extra)
            }
            if (failing) {
                throw new IllegalStateException('failed after super.refresh()')
            }
        })
        env.addPropertySource(new MapPropertySource('data', data))
        env.start()

        when: "one refreshes without a change, the other adds the property and fails, and the first then changes it and fails"
        Throwable failure = null
        Thread first = parkIn(parking) {
            added.put(Thread.currentThread(), PropertySource.of('extra', ['app.value': 'c'], 100))
            try {
                env.refreshAndDiff()
            } catch (IllegalStateException e) {
                failure = e
            }
        }
        data.put('app.value', 'b')
        Throwable otherFailure = null
        try {
            env.refreshAndDiff()
        } catch (IllegalStateException e) {
            otherFailure = e
        }
        release(parking, first)
        failing = false

        then:
        failure != null
        otherFailure != null
        env.getProperty('app.value', String).get() == 'c'
        env.refreshAndDiff() == ['app.value': 'b']
        env.refreshAndDiff() == [:]

        cleanup:
        parking.release.countDown()
        env.stop()
    }

    void "refreshAndDiff reports what an override of refresh changes itself: #how"() {
        given:
        Map<String, Object> data = ['app.value': 'a', 'app.same': 'same']
        DefaultEnvironment env = new OverridingEnvironment(override)
        env.addPropertySource(new MapPropertySource('data', data))
        env.start()

        when:
        data.put('app.value', 'b')
        Map<String, Object> diff = env.refreshAndDiff()

        then:
        diff == expected
        env.getProperty('app.value', String).get() == 'b'

        cleanup:
        env.stop()

        where:
        how                              | override                                                                                                      | expected
        'an add after super.refresh()'   | { e -> e.superRefresh(); e.addPropertySource(PropertySource.of('extra', ['app.extra': 'extra'])) }             | ['app.value': 'a', 'app.extra': 'extra']
        'a stop and a start of its own'  | { e -> e.stop(); e.start() }                                                                                  | ['app.value': 'a']
        'only super.refresh()'           | { e -> e.superRefresh() }                                                                                     | ['app.value': 'a']
    }

    void "what a refresh changed while a refreshAndDiff gave up waiting for it is reported by the next refreshAndDiff, once: #when"() {
        given:
        Map<String, Object> data = ['first.value': 'a', 'second.value': 'x']
        Gate gate = new Gate()
        DefaultEnvironment env = new DefaultEnvironment(withoutDefaultPropertySources())
        env.addPropertySource(new MapPropertySource('data', data))
        env.addPropertySource(gate)
        env.start()

        when: "a plain refresh, which reports to nobody, is parked, and a refreshAndDiff gives up waiting for it"
        if (changedBefore) {
            data.put('first.value', 'b')
        }
        Thread refresher = parkIn(gate) { env.refresh() }
        data.put('second.value', 'y')
        Map<String, Object> deferred = null
        Thread caller = daemon('caller') { deferred = env.refreshAndDiff() }
        caller.join(WAIT_SECONDS * 1000L)
        boolean returnedWhileParked = !caller.alive
        release(gate, refresher)

        then:
        returnedWhileParked
        deferred == [:]
        env.getProperty('second.value', String).get() == 'y'

        when:
        Map<String, Object> next = env.refreshAndDiff()

        then:
        next == reported
        env.refreshAndDiff() == [:]

        cleanup:
        gate.release.countDown()
        env.stop()

        where:
        changedBefore | reported                                  | when
        false         | ['second.value': 'x']                     | 'read once more'
        true          | ['first.value': 'a', 'second.value': 'x'] | 'read by the refresh itself and once more'
    }

    /**
     * A property source that changes a value and refreshes the environment the first time it is read.
     */
    static class RefreshesOnce implements PropertySource {
        private final DefaultEnvironment env
        private final NeedsLock needsLock
        private final Map<String, Object> data
        private final AtomicBoolean refreshed = new AtomicBoolean()

        RefreshesOnce(DefaultEnvironment env, NeedsLock needsLock, Map<String, Object> data) {
            this.env = env
            this.needsLock = needsLock
            this.data = data
        }

        @Override
        String getName() { 'refreshing' }

        @Override
        Object get(String key) { null }

        @Override
        Iterator<String> iterator() {
            if (refreshed.compareAndSet(false, true)) {
                needsLock.arm()
                data.put('app.value', 'b')
                env.refresh()
            }
            return Collections.emptyIterator()
        }
    }

    /**
     * An environment that, once armed, parks a thread that looks for the refresh of another one.
     */
    static class LooksLateEnvironment extends DefaultEnvironment {
        final RefreshTestSupport.Parking looking = new RefreshTestSupport.Parking()

        LooksLateEnvironment() {
            super(RefreshTestSupport.withoutDefaultPropertySources())
        }

        @Override
        boolean isRefreshedByAnotherThread() {
            looking.pass()
            return super.isRefreshedByAnotherThread()
        }
    }

    static class OverridingEnvironment extends DefaultEnvironment {
        private final Closure<?> override

        OverridingEnvironment(Closure<?> override) {
            super(RefreshTestSupport.withoutDefaultPropertySources())
            this.override = override
        }

        @Override
        Environment refresh() {
            override.call(this)
            return this
        }

        void superRefresh() {
            super.refresh()
        }
    }
}
