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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.watch.BeanExecutableMethod
import io.micronaut.context.watch.ExecutableMethodChange
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.retry.BulkheadRegistry
import io.micronaut.retry.annotation.Bulkhead
import io.micronaut.retry.annotation.Retryable
import io.micronaut.retry.exception.BulkheadFullException
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class BulkheadSpec extends Specification {

    @Shared @AutoCleanup ApplicationContext context = ApplicationContext.run('bulkhead.configured': '1')
    PollingConditions conditions = new PollingConditions(timeout: 5)

    private static Throwable failure(CompletableFuture<?> future) {
        try {
            future.get(5, TimeUnit.SECONDS)
            return null
        } catch (ExecutionException e) {
            return e.cause
        }
    }

    void "calls beyond the limit fail at once, and a call that ends gives its place back"() {
        given:
        Calls calls = context.getBean(Calls)

        when: "two calls are running"
        CompletableFuture<String> first = calls.twoAtOnce()
        CompletableFuture<String> second = calls.twoAtOnce()

        then:
        calls.twoAtOnce.size() == 2
        !first.done

        when: "a third comes"
        CompletableFuture<String> third = calls.twoAtOnce()

        then: "it fails without the method being called"
        failure(third) instanceof BulkheadFullException
        failure(third).message.contains("is full: 2 calls are running")
        calls.twoAtOnce.size() == 2

        when: "the first ends"
        calls.twoAtOnce[0].complete("one")
        CompletableFuture<String> fourth = calls.twoAtOnce()

        then: "there is a place again"
        first.get() == "one"
        calls.twoAtOnce.size() == 3

        when: "a call fails"
        calls.twoAtOnce[1].completeExceptionally(new IllegalStateException("bad"))

        then: "its place is free too"
        failure(second) instanceof IllegalStateException
        calls.twoAtOnce().with { calls.twoAtOnce.size() == 4 }

        cleanup:
        calls.twoAtOnce.each { it.complete("end") }
    }

    void "a call waits for a place without a thread, and is called when another leaves"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        CompletableFuture<String> first = calls.waiting()
        CompletableFuture<String> second = calls.waiting()

        then: "the second has not reached the method"
        calls.waiting.size() == 1
        !second.done

        when:
        calls.waiting[0].complete("one")

        then: "it does when the first has left"
        first.get() == "one"
        conditions.eventually {
            calls.waiting.size() == 2
        }

        when:
        calls.waiting[1].complete("two")

        then:
        second.get(5, TimeUnit.SECONDS) == "two"
    }

    void "a call that waited is called with the propagated context of its caller, in either mode of propagation"() {
        given:
        ApplicationContext scoped = ApplicationContext.run('micronaut.propagation': mode)
        Calls calls = scoped.getBean(Calls)

        when: "the second call is made with a context of its own, and the first ends on another thread"
        CompletableFuture<String> first = calls.waiting()
        CompletableFuture<String> second = PropagatedContext.getOrEmpty().plus(new Caller("second")).propagate({ calls.waiting() } as java.util.function.Supplier)
        CompletableFuture.runAsync { calls.waiting[0].complete("one") }.get(5, TimeUnit.SECONDS)

        then:
        first.get(5, TimeUnit.SECONDS) == "one"
        conditions.eventually {
            calls.waiting.size() == 2
        }
        calls.callers == [null, "second"]

        cleanup:
        calls.waiting.each { it.complete("end") }
        scoped.close()

        where:
        mode << ["thread-local", "scoped-value"]
    }

    void "a call that waited too long fails, and the place it waited for is not lost"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        CompletableFuture<String> first = calls.shortWait()
        CompletableFuture<String> second = calls.shortWait()

        then:
        failure(second) instanceof BulkheadFullException
        calls.shortWait.size() == 1

        when:
        calls.shortWait[0].complete("one")
        CompletableFuture<String> third = calls.shortWait()

        then:
        first.get() == "one"
        calls.shortWait.size() == 2

        cleanup:
        calls.shortWait.each { it.complete("end") }
    }

    void "a method that answers on its thread holds its place while it runs"() {
        given:
        Calls calls = context.getBean(Calls)
        CountDownLatch entered = new CountDownLatch(1)
        CountDownLatch leave = new CountDownLatch(1)
        CompletableFuture<String> running = CompletableFuture.supplyAsync { calls.blocking(entered, leave) }
        entered.await(5, TimeUnit.SECONDS)

        when:
        calls.blocking(new CountDownLatch(1), new CountDownLatch(0))

        then:
        thrown(BulkheadFullException)

        when:
        leave.countDown()

        then:
        running.get(5, TimeUnit.SECONDS) == "done"
        calls.blocking(new CountDownLatch(1), new CountDownLatch(0)) == "done"
    }

    void "a method that answers on its thread waits on it"() {
        given:
        Calls calls = context.getBean(Calls)
        CountDownLatch entered = new CountDownLatch(1)
        CountDownLatch leave = new CountDownLatch(1)
        CompletableFuture<String> running = CompletableFuture.supplyAsync { calls.blockingWaits(entered, leave) }
        entered.await(5, TimeUnit.SECONDS)

        when:
        CompletableFuture<String> waits = CompletableFuture.supplyAsync { calls.blockingWaits(new CountDownLatch(1), new CountDownLatch(0)) }
        Thread.sleep(100)

        then:
        !waits.done

        when:
        leave.countDown()

        then:
        running.get(5, TimeUnit.SECONDS) == "done"
        waits.get(5, TimeUnit.SECONDS) == "done"
    }

    void "a publisher holds its place from its subscription to its end or its cancellation"() {
        given:
        Calls calls = context.getBean(Calls)

        when: "a publisher nobody subscribed to"
        Publisher<String> unused = calls.reactive()

        then: "takes no place"
        unused != null
        calls.reactive.get() == 0

        when:
        def first = Mono.from(calls.reactive()).subscribe()

        then:
        conditions.eventually { calls.reactive.get() == 1 }

        when:
        Mono.from(calls.reactive()).block()

        then:
        thrown(BulkheadFullException)
        calls.reactive.get() == 1

        when: "the subscriber cancels"
        first.dispose()
        def third = Mono.from(calls.reactive()).subscribe()

        then:
        conditions.eventually { calls.reactive.get() == 2 }

        cleanup:
        third?.dispose()
    }

    void "a subscriber that cancels while it waits is not handed a place"() {
        given:
        Calls calls = context.getBean(Calls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        when:
        def first = Mono.from(calls.reactiveWaits()).subscribe()
        def second = Mono.from(calls.reactiveWaits()).subscribe()

        then:
        conditions.eventually {
            registry.findSnapshot("reactive-waits").get().active() == 1
            registry.findSnapshot("reactive-waits").get().waiting() == 1
        }

        when:
        second.dispose()
        first.dispose()

        then:
        conditions.eventually {
            registry.findSnapshot("reactive-waits").get().active() == 0
            registry.findSnapshot("reactive-waits").get().waiting() == 0
        }
        calls.reactiveWaits.get() == 1
    }

    void "a call that waited is not called on the thread of the call that left"() {
        given:
        Calls calls = context.getBean(Calls)
        calls.mixedThreads.clear()
        calls.mixed.clear()
        CountDownLatch entered = new CountDownLatch(1)
        CountDownLatch leave = new CountDownLatch(1)
        AtomicReference<Thread> leaves = new AtomicReference<>()
        CompletableFuture<String> running = CompletableFuture.supplyAsync {
            leaves.set(Thread.currentThread())
            calls.mixedBlocking(entered, leave)
        }
        entered.await(5, TimeUnit.SECONDS)

        when: "a method that returns a stage waits for the place of one that answers on its thread"
        CompletableFuture<String> waits = calls.mixedAsync()

        then:
        !waits.done
        calls.mixedThreads.empty

        when:
        leave.countDown()

        then: "the first returns, and a thread of the executor calls the second"
        running.get(5, TimeUnit.SECONDS) == "done"
        conditions.eventually {
            calls.mixed.size() == 1
        }
        calls.mixedThreads.size() == 1
        calls.mixedThreads[0] != leaves.get()
        calls.mixedThreads[0] != Thread.currentThread()

        when:
        calls.mixed[0].complete("waited")

        then:
        waits.get(5, TimeUnit.SECONDS) == "waited"
    }

    void "a subscriber that waited is not subscribed on the thread of the call that left"() {
        given:
        Calls calls = context.getBean(Calls)
        calls.mixedThreads.clear()
        calls.mixed.clear()
        CountDownLatch entered = new CountDownLatch(1)
        CountDownLatch leave = new CountDownLatch(1)
        AtomicReference<Thread> leaves = new AtomicReference<>()
        CompletableFuture<String> running = CompletableFuture.supplyAsync {
            leaves.set(Thread.currentThread())
            calls.mixedBlocking(entered, leave)
        }
        entered.await(5, TimeUnit.SECONDS)

        when:
        CompletableFuture<String> waits = Mono.from(calls.mixedReactive()).toFuture()

        then:
        !waits.done
        calls.mixedThreads.empty

        when:
        leave.countDown()

        then:
        running.get(5, TimeUnit.SECONDS) == "done"
        waits.get(5, TimeUnit.SECONDS) == "reactive"
        calls.mixedThreads.size() == 1
        calls.mixedThreads[0] != leaves.get()
        calls.mixedThreads[0] != Thread.currentThread()
    }

    void "a call that is cancelled before the executor goes on with it gives its place back"() {
        given: "an executor with one thread, which is busy"
        ApplicationContext busy = ApplicationContext.run(
            'bulkhead.configured': '1',
            'micronaut.executors.blocking.type': 'fixed',
            'micronaut.executors.blocking.n-threads': 1
        )
        Calls calls = busy.getBean(Calls)
        BulkheadRegistry registry = busy.getBean(BulkheadRegistry)
        ExecutorService blocking = busy.getBean(ExecutorService, Qualifiers.byName("blocking"))
        CountDownLatch occupied = new CountDownLatch(1)
        CountDownLatch release = new CountDownLatch(1)
        blocking.execute {
            occupied.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        occupied.await(5, TimeUnit.SECONDS)

        when: "a call waits for the place of another, which leaves"
        CompletableFuture<String> first = calls.queued()
        CompletableFuture<String> second = calls.queued()
        calls.queued[0].complete("one")

        then: "the place is the second call's, which the executor has not gone on with"
        first.get(5, TimeUnit.SECONDS) == "one"
        registry.findSnapshot("queued").get().active() == 1
        registry.findSnapshot("queued").get().waiting() == 0
        calls.queued.size() == 1

        when:
        second.cancel(false)

        then: "the place is free at once"
        registry.findSnapshot("queued").get().active() == 0

        when: "the executor is free"
        release.countDown()
        CompletableFuture<String> third = calls.queued()

        then: "the cancelled call is not made, and the next one is"
        calls.queued.size() == 2
        !third.done
        registry.findSnapshot("queued").get().active() == 1

        cleanup:
        release.countDown()
        busy.close()
    }

    void "a thread that is interrupted while it waits is not told that the bulkhead is full, and does not call the method"() {
        given:
        Calls calls = context.getBean(Calls)
        CountDownLatch entered = new CountDownLatch(1)
        CountDownLatch leave = new CountDownLatch(1)
        CompletableFuture<String> running = CompletableFuture.supplyAsync { calls.blockingWaits(entered, leave) }
        entered.await(5, TimeUnit.SECONDS)
        CountDownLatch called = new CountDownLatch(1)
        AtomicReference<Throwable> failed = new AtomicReference<>()
        AtomicBoolean interrupted = new AtomicBoolean()
        Thread waiter = new Thread({
            try {
                calls.blockingWaits(called, new CountDownLatch(0))
            } catch (Throwable e) {
                failed.set(e)
                interrupted.set(Thread.currentThread().isInterrupted())
            }
        })
        waiter.start()
        conditions.eventually {
            waiter.state == Thread.State.TIMED_WAITING
        }

        when:
        waiter.interrupt()
        waiter.join(5000)

        then:
        failed.get() instanceof CancellationException
        failed.get().cause instanceof InterruptedException
        interrupted.get()
        called.count == 1

        when: "the call that held the place leaves"
        leave.countDown()

        then: "the place is free, and was not handed to the thread that no longer waits"
        running.get(5, TimeUnit.SECONDS) == "done"
        calls.blockingWaits(new CountDownLatch(1), new CountDownLatch(0)) == "done"
    }

    void "the registry names the bulkheads of the application before a call reaches them"() {
        given:
        ApplicationContext fresh = ApplicationContext.run('bulkhead.configured': '1')

        when:
        BulkheadRegistry registry = fresh.getBean(BulkheadRegistry)

        then:
        registry.names.containsAll(["shared", "reactive-waits", "disagree", "mixed"])
        with(registry.findSnapshot("mixed").get()) {
            maxConcurrent() == 1
            active() == 0
            waiting() == 0
        }

        cleanup:
        fresh.close()
    }

    void "a named bulkhead goes with the last method that declares its number, and the methods left declare it anew"() {
        given:
        NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, null)
        BeanDefinition<Calls> definition = context.getBeanDefinition(Calls)
        BeanExecutableMethod<Bulkhead> one = new BeanExecutableMethod<>(definition, definition.getRequiredMethod("disagreeOne"))
        BeanExecutableMethod<Bulkhead> two = new BeanExecutableMethod<>(definition, definition.getRequiredMethod("disagreeTwo"))

        when: "the first batch has both methods"
        named.onChange(new ExecutableMethodChange<Bulkhead>([one, two], [], [one, two], true))

        then: "the bulkhead is the one of the first"
        named.findSnapshot("disagree").get().maxConcurrent() == 1

        when: "a reload removes the first"
        named.onChange(new ExecutableMethodChange<Bulkhead>([], [one], [two], false))

        then: "the bulkhead is the one of the second"
        named.findSnapshot("disagree").get().maxConcurrent() == 2

        when: "a reload removes the second"
        named.onChange(new ExecutableMethodChange<Bulkhead>([], [two], [], false))

        then:
        !named.names.contains("disagree")
    }

    void "a method that its calls told of goes with the watch that tells of it later"() {
        given:
        NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, null)
        BeanDefinition<Calls> definition = context.getBeanDefinition(Calls)
        ExecutableMethod<?, ?> method = definition.getRequiredMethod("disagreeOne")
        BeanExecutableMethod<Bulkhead> one = new BeanExecutableMethod<>(definition, method)

        when: "a call comes before the watch"
        NamedBulkheads.Declaration called = named.declaration(method)
        named.plan(called)
        BulkheadPermits permits = named.join(called)
        named.onChange(new ExecutableMethodChange<Bulkhead>([one], [], [one], false))

        then: "the bulkhead stays"
        called.gone
        !named.declaration(method).is(called)
        named.join(named.declaration(method)).is(permits)
        named.@declared.size() == 1

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([], [one], [], false))

        then:
        permits.replaced
        named.names.empty
    }

    void "methods of one name share the places, and the registry says how full it is"() {
        given:
        Calls calls = context.getBean(Calls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        when:
        CompletableFuture<String> one = calls.sharedOne()
        CompletableFuture<String> two = calls.sharedTwo()

        then:
        failure(two) instanceof BulkheadFullException
        failure(two).message.contains("[shared]")
        registry.names.contains("shared")
        with(registry.findSnapshot("shared").get()) {
            maxConcurrent() == 1
            active() == 1
            waiting() == 0
        }

        when:
        calls.shared[0].complete("one")

        then:
        one.get() == "one"
        registry.findSnapshot("shared").get().active() == 0
        registry.findSnapshot("unknown").empty
    }

    void "methods of one name that declare different limits fail"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        calls.disagreeOne().complete("x")
        CompletableFuture<String> two = calls.disagreeTwo()

        then:
        failure(two) instanceof IllegalStateException
        failure(two).message.contains("The bulkhead [disagree] runs 1 calls at the same time")
        failure(two).message.contains("disagreeTwo declares 2")
    }

    void "the limit is read from the configuration"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        CompletableFuture<String> first = calls.configured()
        CompletableFuture<String> second = calls.configured()

        then:
        !first.done
        failure(second) instanceof BulkheadFullException
    }

    void "a setting that cannot be read is an error and not the default"() {
        given:
        Calls calls = context.getBean(Calls)

        expect:
        failure(calls.manyAtOnce()) instanceof IllegalStateException
        failure(calls.manyAtOnce()).message.contains("maxConcurrent is [many] and must be a number of at least 1")
        failure(calls.noneAtOnce()).message.contains("maxConcurrent is [0] and must be a number of at least 1")
        failure(calls.waitsAWhile()).message.contains("maxWait is [a while] and must be a time")
    }

    void "a long line of calls that end at once is handed the place one after the other"() {
        given:
        Calls calls = context.getBean(Calls)
        int line = 20_000

        when: "a call holds the place, and the line forms behind it"
        CompletableFuture<String> first = calls.endsAtOnce(new CompletableFuture<String>())
        List<CompletableFuture<String>> waiting = (1..line).collect { calls.endsAtOnce(CompletableFuture.completedFuture("done")) }

        then:
        !waiting.any { it.done }

        when: "the first ends, and each call that is handed the place ends in the hand-over"
        calls.endsAtOnce[0].complete("first")

        then: "every one of them was called, on a stack that did not grow with the line"
        first.get(5, TimeUnit.SECONDS) == "first"
        waiting.every { it.get(5, TimeUnit.SECONDS) == "done" }
        calls.endsAtOnce.size() == line + 1
        failure(calls.endsAtOnce(CompletableFuture.completedFuture("after"))) == null
    }

    void "each attempt of a retry asks for a place"() {
        given:
        Calls calls = context.getBean(Calls)

        when: "a call holds the one place and leaves while another retries"
        CompletableFuture<String> first = calls.retried()
        CompletableFuture<String> second = calls.retried()
        Thread.sleep(50)
        calls.retried[0].complete("one")

        then:
        first.get() == "one"
        conditions.eventually { calls.retried.size() == 2 }

        when:
        calls.retried[1].complete("two")

        then:
        second.get(5, TimeUnit.SECONDS) == "two"
    }

    static record Caller(String name) implements PropagatedContextElement {
    }

    @Singleton
    static class Calls {
        final List<CompletableFuture<String>> twoAtOnce = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> waiting = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> shortWait = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> shared = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> retried = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> endsAtOnce = Collections.synchronizedList(new ArrayList<CompletableFuture<String>>())
        final List<String> callers = Collections.synchronizedList(new ArrayList<String>())
        final AtomicInteger reactive = new AtomicInteger()
        final AtomicInteger reactiveWaits = new AtomicInteger()
        final List<CompletableFuture<String>> mixed = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> queued = new CopyOnWriteArrayList<>()
        final List<Thread> mixedThreads = new CopyOnWriteArrayList<>()

        private static CompletableFuture<String> pending(List<CompletableFuture<String>> calls) {
            CompletableFuture<String> future = new CompletableFuture<>()
            calls.add(future)
            return future
        }

        @Bulkhead(maxConcurrent = "2")
        CompletableFuture<String> twoAtOnce() {
            pending(twoAtOnce)
        }

        @Bulkhead(maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> waiting() {
            callers.add(PropagatedContext.getOrEmpty().find(Caller).map { it.name() }.orElse(null))
            pending(waiting)
        }

        @Bulkhead(maxConcurrent = "1", maxWait = "100ms")
        CompletableFuture<String> shortWait() {
            pending(shortWait)
        }

        @Bulkhead(maxConcurrent = "1")
        String blocking(CountDownLatch entered, CountDownLatch leave) {
            entered.countDown()
            leave.await(5, TimeUnit.SECONDS)
            "done"
        }

        @Bulkhead(maxConcurrent = "1", maxWait = "10s")
        String blockingWaits(CountDownLatch entered, CountDownLatch leave) {
            entered.countDown()
            leave.await(5, TimeUnit.SECONDS)
            "done"
        }

        @Bulkhead(maxConcurrent = "1")
        Publisher<String> reactive() {
            Mono.<String> never().doOnSubscribe { reactive.incrementAndGet() }
        }

        @Bulkhead(name = "reactive-waits", maxConcurrent = "1", maxWait = "10s")
        Publisher<String> reactiveWaits() {
            Mono.<String> never().doOnSubscribe { reactiveWaits.incrementAndGet() }
        }

        @Bulkhead(name = "shared", maxConcurrent = "1")
        CompletableFuture<String> sharedOne() {
            pending(shared)
        }

        @Bulkhead(name = "shared", maxConcurrent = "1")
        CompletableFuture<String> sharedTwo() {
            pending(shared)
        }

        @Bulkhead(name = "mixed", maxConcurrent = "1", maxWait = "10s")
        String mixedBlocking(CountDownLatch entered, CountDownLatch leave) {
            entered.countDown()
            leave.await(5, TimeUnit.SECONDS)
            "done"
        }

        @Bulkhead(name = "mixed", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> mixedAsync() {
            mixedThreads.add(Thread.currentThread())
            pending(mixed)
        }

        @Bulkhead(name = "mixed", maxConcurrent = "1", maxWait = "10s")
        Publisher<String> mixedReactive() {
            mixedThreads.add(Thread.currentThread())
            Mono.just("reactive")
        }

        @Bulkhead(name = "queued", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> queued() {
            pending(queued)
        }

        @Bulkhead(name = "disagree", maxConcurrent = "1")
        CompletableFuture<String> disagreeOne() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "disagree", maxConcurrent = "2")
        CompletableFuture<String> disagreeTwo() {
            new CompletableFuture<String>()
        }

        @Bulkhead(maxConcurrent = '${bulkhead.configured}')
        CompletableFuture<String> configured() {
            new CompletableFuture<String>()
        }

        @Bulkhead(maxConcurrent = "many")
        CompletableFuture<String> manyAtOnce() {
            new CompletableFuture<String>()
        }

        @Bulkhead(maxConcurrent = "0")
        CompletableFuture<String> noneAtOnce() {
            new CompletableFuture<String>()
        }

        @Bulkhead(maxWait = "a while")
        CompletableFuture<String> waitsAWhile() {
            new CompletableFuture<String>()
        }

        @Bulkhead(maxConcurrent = "1", maxWait = "30s")
        CompletableFuture<String> endsAtOnce(CompletableFuture<String> work) {
            endsAtOnce.add(work)
            work
        }

        @Retryable(attempts = "20", delay = "20ms")
        @Bulkhead(maxConcurrent = "1")
        CompletableFuture<String> retried() {
            pending(retried)
        }
    }
}
