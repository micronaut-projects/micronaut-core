/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.retry.intercept

import groovy.transform.CompileStatic
import org.junit.jupiter.api.Assumptions
import org.jspecify.annotations.Nullable
import org.reactivestreams.Publisher
import reactor.core.Disposable
import reactor.core.Exceptions
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

class DefaultRetryRunnerPublisherSpec extends Specification {

    private static final Duration TIMEOUT = Duration.ofSeconds(20)
    private static final RetrySleeper SLEEPER = { long millis -> Thread.sleep(millis) } as RetrySleeper

    // what Reactor's scheduler tasks could not deliver, such as a StackOverflowError
    List<Throwable> uncaught = new CopyOnWriteArrayList<>()

    @AutoCleanup('shutdownNow')
    ScheduledExecutorService smallStack = Executors.newSingleThreadScheduledExecutor { Runnable r ->
        Thread thread = new Thread(null, r, "retry-small-stack", 256 * 1024)
        thread.uncaughtExceptionHandler = { Thread t, Throwable e -> uncaught << e } as Thread.UncaughtExceptionHandler
        thread
    }

    @AutoCleanup('shutdownNow')
    ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()

    List<List<Object>> events = new CopyOnWriteArrayList<>()
    RetryEventEmitter emitter = { MutableRetryState state, Throwable exception ->
        events << [exception, state.currentAttempt()]
    } as RetryEventEmitter

    PollingConditions conditions = new PollingConditions(timeout: 10)

    void "a publisher retried #retries times on a 256 KB stack ends with the outcome of its last attempt"() {
        given: "control: the JVM honours the small stack, which a platform may ignore"
        int smallDepth = 0
        int referenceDepth = 0
        // twice, so that both are measured with the recursion compiled alike
        2.times {
            smallDepth = smallStack.submit({ StackDepth.measure() } as Callable<Integer>).get()
            referenceDepth = StackDepth.measureOnThread(1024 * 1024)
        }
        // about 6 when 256 KB is honoured, about 1 or less on a default stack of 1 MB or more; a
        // JVM may ignore the requested size, and then this test proves nothing: the end-to-end
        // tests of ReactiveRetryDepthSpec run on the default stack whatever the platform does
        Assumptions.assumeTrue(smallDepth * 2 < referenceDepth,
            "the JVM ignores the requested stack size: " + smallDepth + " frames on 256 KB, " + referenceDepth + " on 1 MB")

        and: "a runner whose delays and attempts all run on one thread with a small stack"
        DefaultRetryRunner runner = new DefaultRetryRunner(smallStack, SLEEPER, Schedulers.fromExecutorService(smallStack))
        RecordingRetry state = new RecordingRetry(retries, Duration.ZERO)
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            int n = calls.incrementAndGet()
            n > succeedAfter ? Mono.just("ok") : Mono.<String>error(new IllegalStateException("attempt " + n))
        } as Supplier<Publisher<String>>
        String terminalThread = null

        when:
        Object outcome
        try {
            outcome = Flux.from(runner.executePublisher(supplier, state, "small-stack", emitter))
                .doOnEach { if (it.onComplete || it.onError) terminalThread = Thread.currentThread().name }
                // retries without delay take milliseconds: a timeout means the stack overflowed on
                // the small-stack thread, and the StackOverflowError is in uncaught
                .blockLast(Duration.ofSeconds(5))
        } catch (Throwable e) {
            outcome = Exceptions.unwrap(e)
        }

        then: "the outcome is the supplier's own, not a timeout"
        uncaught.isEmpty()
        expectedOutcome(outcome)
        calls.get() == retries + 1
        state.currentAttempt() == attempts
        events.size() == retries
        terminalThread == "retry-small-stack"

        where:
        retries | succeedAfter | attempts | expectedOutcome
        5000    | 5000         | 5000     | { it == "ok" }
        // the refused canRetry counts as an attempt too
        5000    | 5001         | 5001     | { it instanceof IllegalStateException && it.message == "attempt 5001" }
    }

    void "each retry emits one event with the exception and the retry number, and a success closes once"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(5, Duration.ZERO)
        List<Throwable> failures = (1..3).collect { new IllegalStateException("attempt " + it) }
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            int n = calls.incrementAndGet()
            n <= 3 ? Mono.<String>error(failures[n - 1]) : Mono.just("ok")
        } as Supplier<Publisher<String>>

        when:
        String result = Flux.from(runner.executePublisher(supplier, state, "events", emitter)).blockLast(TIMEOUT)

        then:
        result == "ok"
        calls.get() == 4
        events.size() == 3
        events*.get(0).withIndex().every { Object exception, int i -> exception.is(failures[i]) }
        events*.get(1) == [1, 2, 3]
        closedOnce(state)
        state.cancels.get() == 0
        state.uncaptured.isEmpty()
    }

    void "exhausted retries close the state once with the last exception, which reaches the caller"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(2, Duration.ZERO)
        List<Throwable> failures = (1..3).collect { new IllegalStateException("attempt " + it) }
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            Mono.<String>error(failures[calls.getAndIncrement()])
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "exhausted", emitter))

        then:
        failure.is(failures[2])
        calls.get() == 3
        events*.get(1) == [1, 2]
        state.closed.size() == 1
        state.closed[0].is(failures[2])
        state.cancels.get() == 0
    }

    void "each delay is the state's next delay, scheduled on the delay scheduler"() {
        given:
        RecordingScheduler scheduler = new RecordingScheduler(Schedulers.fromExecutorService(executor))
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER, scheduler)
        SimpleRetry state = new SimpleRetry(3, 2, Duration.ofMillis(10), 0)
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            int n = calls.incrementAndGet()
            n <= 3 ? Mono.<String>error(new IllegalStateException("attempt " + n)) : Mono.just("ok")
        } as Supplier<Publisher<String>>

        expect:
        Flux.from(runner.executePublisher(supplier, state, "exact-delays", emitter)).blockLast(TIMEOUT) == "ok"
        scheduler.delays == [10L, 20L, 40L]
    }

    void "the delays between attempts grow by the multiplier and run on Reactor's parallel scheduler by default"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        SimpleRetry state = new SimpleRetry(2, 2, Duration.ofMillis(50), 0)
        List<String> threads = new CopyOnWriteArrayList<>()
        Supplier<Publisher<String>> supplier = {
            threads << Thread.currentThread().name
            threads.size() <= 2 ? Mono.<String>error(new IllegalStateException("attempt " + threads.size())) : Mono.just("ok")
        } as Supplier<Publisher<String>>

        when:
        long start = System.nanoTime()
        String result = Flux.from(runner.executePublisher(supplier, state, "delays", emitter)).blockLast(TIMEOUT)
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - start).toMillis()

        then: "50 ms, then 100 ms"
        result == "ok"
        elapsedMillis >= 150
        threads.size() == 3
        threads[1].startsWith("parallel-")
        threads[2].startsWith("parallel-")
    }

    void "cancelling while a retry is pending attempts no more and ends the state as cancelled"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(1, Duration.ofSeconds(10))
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>error(new IllegalStateException("fail"))
        } as Supplier<Publisher<String>>

        when: "the first attempt fails and its retry waits for 10 seconds"
        Disposable subscription = Flux.from(runner.executePublisher(supplier, state, "cancel-delay", emitter)).subscribe({}, {})
        conditions.eventually {
            assert events.size() == 1
        }
        subscription.dispose()

        then:
        calls.get() == 1
        state.cancels.get() == 1
        state.closed.isEmpty()
    }

    void "cancelling an attempt in flight cancels it and ends the state as cancelled"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(1, Duration.ZERO)
        AtomicBoolean cancelled = new AtomicBoolean()
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>never().doOnCancel { cancelled.set(true) }
        } as Supplier<Publisher<String>>

        when:
        Disposable subscription = Flux.from(runner.executePublisher(supplier, state, "cancel-attempt", emitter)).subscribe({}, {})
        subscription.dispose()

        then:
        cancelled.get()
        calls.get() == 1
        state.cancels.get() == 1
        state.closed.isEmpty()
        events.isEmpty()
    }

    void "a retried flux subscribes a fresh publisher and does not replay the items of a failed attempt"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO)
        IllegalStateException failure = new IllegalStateException("after a")
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet() == 1 ? Flux.concat(Flux.just("a"), Flux.<String>error(failure)) : Flux.just("b")
        } as Supplier<Publisher<String>>

        when:
        List<String> items = Flux.from(runner.executePublisher(supplier, state, "flux", emitter)).collectList().block(TIMEOUT)

        then:
        items == ["a", "b"]
        calls.get() == 2
        events.size() == 1
        events[0][0].is(failure)
        closedOnce(state)
    }

    void "an exception the state does not capture is not retried and reaches the caller as is"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO, RuntimeException)
        IOException checked = new IOException("not captured")
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>error(checked)
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "uncaptured", emitter))

        then:
        failure.is(checked)
        calls.get() == 1
        events.isEmpty()
        state.uncaptured.size() == 1
        state.uncaptured[0].is(checked)
        state.closed.isEmpty()
    }

    void "an exception thrown by a retry listener reaches the caller with the attempt's exception suppressed, and releases the state"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO)
        IllegalStateException attemptFailure = new IllegalStateException("attempt 1")
        IllegalArgumentException listenerFailure = new IllegalArgumentException("listener")
        RetryEventEmitter throwing = { MutableRetryState s, Throwable e -> throw listenerFailure } as RetryEventEmitter
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>error(attemptFailure)
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "throwing-listener", throwing))

        then:
        failure.is(listenerFailure)
        failure.suppressed.any { it.is(attemptFailure) }
        calls.get() == 1

        and: "the call ends without an outcome"
        state.releases.get() == 1
        state.closed.isEmpty()
        state.cancels.get() == 0
    }

    void "an exception thrown by the retry state reaches the caller with the attempt's exception suppressed, and releases the state"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        IllegalStateException stateFailure = new IllegalStateException("canRetry")
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO) {
            @Override
            boolean canRetry(Throwable exception) {
                throw stateFailure
            }
        }
        IllegalArgumentException attemptFailure = new IllegalArgumentException("attempt 1")
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>error(attemptFailure)
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "throwing-state", emitter))

        then:
        failure.is(stateFailure)
        failure.suppressed.any { it.is(attemptFailure) }
        calls.get() == 1
        events.isEmpty()

        and: "the call ends without an outcome"
        state.releases.get() == 1
        state.closed.isEmpty()
        state.cancels.get() == 0
    }

    void "a delay the scheduler rejects fails the call, and releases the state"() {
        given: "a delay scheduler whose executor is shut down"
        ScheduledExecutorService rejecting = Executors.newSingleThreadScheduledExecutor()
        rejecting.shutdown()
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER, Schedulers.fromExecutorService(rejecting))
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO)
        IllegalStateException attemptFailure = new IllegalStateException("down")
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            Mono.<String>error(attemptFailure)
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "rejected", emitter))

        then: "the rejection reaches the caller with the attempt's exception suppressed"
        failure instanceof RejectedExecutionException
        failure.suppressed.any { it.is(attemptFailure) }
        calls.get() == 1
        events.size() == 1

        and: "the call ends without an outcome"
        state.releases.get() == 1
        state.closed.isEmpty()
        state.cancels.get() == 0
    }

    void "a delay too long for Reactor fails the call with the attempt's exception suppressed, and releases the state"() {
        given: "a multiplier that makes the second delay overflow a Duration in nanoseconds"
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ofMillis(1), 1e300d)
        List<Throwable> failures = (1..2).collect { new IllegalStateException("attempt " + it) }
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            Mono.<String>error(failures[calls.getAndIncrement()])
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "overflowing-delay", emitter))

        then:
        failure instanceof ArithmeticException
        failure.suppressed.any { it.is(failures[1]) }
        calls.get() == 2

        and: "the call ends without an outcome"
        state.releases.get() == 1
        state.closed.isEmpty()
        state.cancels.get() == 0
    }

    void "a subscriber that cancels after a value ends the state as a success"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO)
        Supplier<Publisher<String>> supplier = {
            Flux.concat(Flux.just("a"), Flux.<String>never())
        } as Supplier<Publisher<String>>

        when:
        List<String> items = Flux.from(runner.executePublisher(supplier, state, "cancel-after-value", emitter)).take(1).collectList().block(TIMEOUT)

        then:
        items == ["a"]
        closedOnce(state)
        state.cancels.get() == 0
        events.isEmpty()
    }

    void "a supplier that throws instead of returning a publisher is retried"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(3, Duration.ZERO)
        IllegalStateException thrown = new IllegalStateException("thrown by the supplier")
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            if (calls.incrementAndGet() == 1) {
                throw thrown
            }
            Mono.just("ok")
        } as Supplier<Publisher<String>>

        when:
        String result = Flux.from(runner.executePublisher(supplier, state, "throwing", emitter)).blockLast(TIMEOUT)

        then:
        result == "ok"
        calls.get() == 2
        events.size() == 1
        events[0][0].is(thrown)
        closedOnce(state)
    }

    void "a supplier that returns a null publisher fails each attempt with a NullPointerException"() {
        given:
        DefaultRetryRunner runner = new DefaultRetryRunner(executor, SLEEPER)
        RecordingRetry state = new RecordingRetry(1, Duration.ZERO)
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet()
            null
        } as Supplier<Publisher<String>>

        when:
        Throwable failure = failure(runner.executePublisher(supplier, state, "null", emitter))

        then:
        failure instanceof NullPointerException
        failure.message == "supplier returned null publisher"
        calls.get() == 2
        events.size() == 1
        state.closed.size() == 1
        state.closed[0].is(failure)
    }

    /**
     * The close of a success runs in doFinally, after the blocked caller woke up: await it.
     */
    private void closedOnce(RecordingRetry state) {
        conditions.eventually {
            assert state.closed == [null]
        }
    }

    private static Throwable failure(Publisher<?> publisher) {
        try {
            Flux.from(publisher).blockLast(TIMEOUT)
        } catch (Throwable e) {
            return Exceptions.unwrap(e)
        }
        throw new AssertionError("the publisher did not fail")
    }

    /**
     * Measures how many frames a thread's stack holds.
     */
    @CompileStatic
    static class StackDepth {

        private int depth

        static int measure() {
            StackDepth counter = new StackDepth()
            try {
                counter.recurse()
            } catch (StackOverflowError ignored) {
                // the depth is reached
            }
            counter.depth
        }

        static int measureOnThread(long stackSize) {
            int depth = 0
            Thread thread = new Thread(null, { depth = measure() }, "retry-reference-stack", stackSize)
            thread.start()
            thread.join()
            depth
        }

        private void recurse() {
            depth++
            recurse()
        }
    }

    /**
     * A scheduler that records the delays it is asked for.
     */
    static class RecordingScheduler implements Scheduler {

        final Scheduler delegate
        final List<Long> delays = new CopyOnWriteArrayList<>()

        RecordingScheduler(Scheduler delegate) {
            this.delegate = delegate
        }

        @Override
        Disposable schedule(Runnable task) {
            delegate.schedule(task)
        }

        @Override
        Disposable schedule(Runnable task, long delay, TimeUnit unit) {
            delays << unit.toMillis(delay)
            delegate.schedule(task, delay, unit)
        }

        @Override
        Scheduler.Worker createWorker() {
            delegate.createWorker()
        }

        @Override
        void dispose() {
            delegate.dispose()
        }
    }

    /**
     * A retry state that records how it ends.
     */
    static class RecordingRetry extends SimpleRetry {

        final List<Throwable> closed = new CopyOnWriteArrayList<>()
        final List<Throwable> uncaptured = new CopyOnWriteArrayList<>()
        final AtomicInteger cancels = new AtomicInteger()
        final AtomicInteger releases = new AtomicInteger()

        RecordingRetry(int maxAttempts, Duration delay, @Nullable Class<? extends Throwable> capturedException = null) {
            this(maxAttempts, delay, 1d, capturedException)
        }

        RecordingRetry(int maxAttempts, Duration delay, double multiplier, @Nullable Class<? extends Throwable> capturedException = null) {
            super(maxAttempts, multiplier, delay, null, capturedException, 0)
        }

        @Override
        void close(@Nullable Throwable exception) {
            closed << exception
        }

        @Override
        void onCancel() {
            cancels.incrementAndGet()
        }

        @Override
        void onUncaptured(Throwable exception) {
            uncaptured << exception
        }

        @Override
        void release() {
            releases.incrementAndGet()
        }
    }
}
