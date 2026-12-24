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
import io.micronaut.retry.BulkheadRegistry
import io.micronaut.retry.annotation.Bulkhead
import io.micronaut.retry.annotation.Fallback
import io.micronaut.retry.annotation.Recoverable
import io.micronaut.retry.annotation.Retryable
import io.micronaut.retry.annotation.TimeLimit
import io.micronaut.retry.exception.TimeLimitExceededException
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TimeLimitSpec extends Specification {

    @Shared @AutoCleanup ApplicationContext context = ApplicationContext.run('limit.configured': '100ms')

    private static Throwable failure(CompletableFuture<?> future) {
        try {
            future.get(5, TimeUnit.SECONDS)
            return null
        } catch (ExecutionException e) {
            return e.cause
        }
    }

    void "a result that is there in time is the result"() {
        given:
        Calls calls = context.getBean(Calls)

        expect:
        calls.inTime().get(5, TimeUnit.SECONDS) == "in time"
        Mono.from(calls.reactiveInTime()).block() == "in time"
    }

    void "a stage that is not complete at the limit fails, and a future is cancelled"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        long start = System.nanoTime()
        CompletableFuture<String> result = calls.never()
        Throwable failure = failure(result)
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        then:
        failure instanceof TimeLimitExceededException
        failure.message.endsWith('Calls#never took longer than 100ms')
        millis >= 90
        millis < 3000
        calls.never[0].cancelled
    }

    void "the time a method takes to return its stage or its publisher counts"() {
        given:
        Calls calls = context.getBean(Calls)

        when: "the method takes longer than its limit to return a stage that is complete"
        Throwable late = failure(calls.returnsLate())

        then:
        late instanceof TimeLimitExceededException

        when:
        Mono.from(calls.returnsLatePublisher()).block()

        then:
        thrown(TimeLimitExceededException)
    }

    void "a method that returns a #type and throws after its limit ran out of time, and one that throws before does not"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        Throwable late = failure(call(calls, 200))
        Throwable inTime = failure(call(calls, 0))

        then:
        late instanceof TimeLimitExceededException
        late.suppressed*.message == ["thrown"]
        inTime instanceof IllegalArgumentException
        inTime.message == "thrown"

        where:
        type        | call
        "stage"     | { Calls bean, long millis -> bean.throwsAfter(millis) }
        "publisher" | { Calls bean, long millis -> Mono.from(bean.throwsAfterPublisher(millis)).toFuture() }
    }

    void "a failure of the method is the failure"() {
        given:
        Calls calls = context.getBean(Calls)

        expect:
        failure(calls.fails()) instanceof IllegalArgumentException
    }

    void "a publisher that has not ended at the limit fails and is cancelled"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        List<String> seen = new CopyOnWriteArrayList<>()
        Flux.from(calls.stalls()).doOnNext { seen.add(it) }.blockLast()

        then:
        thrown(TimeLimitExceededException)
        seen == ["one", "two"]
        calls.cancelled.get()
    }

    void "a publisher that fails when the limit cancels it ran out of time"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        Mono.from(calls.failsWhenCancelled()).block()

        then:
        TimeLimitExceededException e = thrown()
        e.suppressed*.message.contains("cancelled")
    }

    void "a publisher that fails in time fails as it does"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        Mono.from(calls.failsInTime()).block()

        then:
        thrown(IllegalArgumentException)
    }

    void "a method that answers on its thread is refused"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        calls.onItsThread()

        then:
        IllegalStateException e = thrown()
        e.message.contains("answers on the thread it is called on")
    }

    void "a limit that is no time is refused"() {
        given:
        Calls calls = context.getBean(Calls)

        expect:
        failure(calls.noTime()).message.contains("[soon] is not a time")
    }

    void "each attempt of a retry has the limit to itself"() {
        given:
        Calls calls = context.getBean(Calls)

        expect: "two attempts run out of time and the third answers"
        calls.retried().get(5, TimeUnit.SECONDS) == "attempt 3"
    }

    void "a fallback answers for a call that ran out of time"() {
        given:
        Slow slow = context.getBean(Slow)

        expect:
        slow.answer().get(5, TimeUnit.SECONDS) == "fallback"
    }

    void "the wait for a place of a bulkhead counts, and a call that ran out of time no longer waits for one"() {
        given:
        Calls calls = context.getBean(Calls)

        when: "a call without a limit holds the one place and a second waits for it"
        CompletableFuture<String> first = calls.holdsPlace()
        CompletableFuture<String> second = calls.limitedPlace()

        then: "the second runs out of time"
        failure(second) instanceof TimeLimitExceededException

        when: "the work of the first ends"
        calls.holdsPlace[0].complete("late")

        then: "the second, which nobody waits for, is not called"
        first.get(5, TimeUnit.SECONDS) == "late"
        Thread.sleep(100)
        calls.limitedPlace.empty

        and: "the place is free"
        calls.limitedPlace().with { calls.limitedPlace.size() == 1 }
    }

    void "the limit cancels the future of the method through a bulkhead, which has its place back"() {
        given:
        Calls calls = context.getBean(Calls)

        when:
        CompletableFuture<String> first = calls.limitedInBulkhead()

        then:
        failure(first) instanceof TimeLimitExceededException
        new PollingConditions(timeout: 5).eventually {
            calls.limitedInBulkhead[0].cancelled
        }

        when: "the next call asks for the one place, for which it does not wait"
        CompletableFuture<String> second = calls.limitedInBulkhead()

        then: "it is called"
        calls.limitedInBulkhead.size() == 2
        failure(second) instanceof TimeLimitExceededException
    }

    void "a caller that #ends ends the call and its limit, also while the call waits for a place"() {
        given:
        Calls calls = context.getBean(Calls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        calls.cancelledCalls.clear()

        when: "a call is running and another waits for its place"
        CompletableFuture<String> first = calls.cancelled()
        CompletableFuture<String> second = calls.cancelled()

        then:
        calls.cancelledCalls.size() == 1
        registry.findSnapshot("cancelled").get().waiting() == 1

        when:
        end(second)

        then: "the second no longer waits"
        registry.findSnapshot("cancelled").get().waiting() == 0

        when:
        end(first)

        then: "the future of the first is cancelled, and its place is free"
        calls.cancelledCalls[0].cancelled
        registry.findSnapshot("cancelled").get().active() == 0
        calls.cancelledCalls.size() == 1

        where:
        ends                    | end
        "cancels"               | { it.cancel(false) }
        "completes its result"  | { it.complete("another") }
    }

    void "a call that ran out of time is withdrawn before the caller is told"() {
        given:
        Calls calls = context.getBean(Calls)
        CompletableFuture<String> first = calls.holdsWithdrawn()

        when: "the caller of a call that waits ends the call it waits for, once it is told of the limit"
        CompletableFuture<String> second = calls.withdrawn()
        CompletableFuture<Boolean> told = second.handle { value, error ->
            boolean ended = calls.holdsWithdrawn[0].complete("left")
            // the place is free while the caller is being told
            Thread.sleep(200)
            ended
        }

        then:
        told.get(5, TimeUnit.SECONDS)
        failure(second) instanceof TimeLimitExceededException
        first.get(5, TimeUnit.SECONDS) == "left"

        and: "the place it freed is not used for the call that ran out of time"
        calls.withdrawnCalls.get() == 0
    }

    void "a stage that cannot be cancelled does not keep its caller from being told of the limit"() {
        given:
        Calls calls = context.getBean(Calls)

        expect:
        failure(calls.uncancellable().toCompletableFuture()) instanceof TimeLimitExceededException
    }

    void "a result that is kept does not keep what comes too late from a stage that cannot be cancelled"() {
        given:
        Calls calls = context.getBean(Calls)
        CompletableFuture<Object> result = calls.uncancellableWork().toCompletableFuture()

        expect:
        failure(result) instanceof TimeLimitExceededException

        when:
        WeakReference<Object> value = late(calls.work)

        then:
        new PollingConditions(timeout: 10).eventually {
            System.gc()
            // a comparison with the value would keep it, in the failure of the attempt before
            assert value.refersTo(null)
        }
        result.completedExceptionally
    }

    private static WeakReference<Object> late(List<CompletableFuture<Object>> work) {
        Object value = new Object()
        work.remove(0).complete(value)
        new WeakReference<Object>(value)
    }

    void "a result does not keep what ends the call once it is complete, #description"() {
        given:
        CancellableResult result = new CancellableResult()

        when:
        ends(result)

        then:
        result.@end.get() == null

        where:
        description                  | ends
        "with a value"               | { it.endWith { }; it.complete("value") }
        "with a failure"             | { it.endWith { }; it.completeExceptionally(new IOException()) }
        "with its caller"            | { it.endWith { }; it.cancel(false) }
        "before it is told how"      | { it.complete("value"); it.endWith { } }
    }

    void "a call that waited is withdrawn before the future its caller cancels says so, #description"() {
        given:
        Calls calls = context.getBean(Calls)
        calls.withdrawnCalls.set(0)
        calls.holdsWithdrawn.clear()
        CompletableFuture<String> first = calls.holdsWithdrawn()

        when: "the caller of a call that waits ends the call it waits for, as soon as its own is cancelled"
        CompletableFuture<String> second = call(calls)
        CompletableFuture<Boolean> told = second.handle { value, error ->
            boolean ended = calls.holdsWithdrawn[0].complete("left")
            // the place is free while the caller is being told
            Thread.sleep(200)
            ended
        }

        then:
        second.cancel(false)
        second.cancelled
        told.get(5, TimeUnit.SECONDS)
        first.get(5, TimeUnit.SECONDS) == "left"

        and: "the place it freed is not used for the call that was cancelled"
        calls.withdrawnCalls.get() == 0

        where:
        description            | call
        "with a limit"         | { Calls bean -> bean.withdrawnByCaller() }
        "with a bulkhead only" | { Calls bean -> bean.withdrawnWithoutLimit() }
    }

    @Singleton
    static class Calls {
        final List<CompletableFuture<String>> never = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> limitedPlace = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> holdsPlace = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> limitedInBulkhead = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> cancelledCalls = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> holdsWithdrawn = new CopyOnWriteArrayList<>()
        final AtomicInteger withdrawnCalls = new AtomicInteger()
        final AtomicBoolean cancelled = new AtomicBoolean()
        final AtomicInteger attempts = new AtomicInteger()

        @TimeLimit("5s")
        CompletableFuture<String> inTime() {
            CompletableFuture.completedFuture("in time")
        }

        @TimeLimit("5s")
        Publisher<String> reactiveInTime() {
            Mono.just("in time")
        }

        @TimeLimit('${limit.configured}')
        CompletableFuture<String> never() {
            CompletableFuture<String> future = new CompletableFuture<>()
            never.add(future)
            future
        }

        @TimeLimit("100ms")
        CompletableFuture<String> returnsLate() {
            Thread.sleep(400)
            CompletableFuture.completedFuture("late")
        }

        @TimeLimit("100ms")
        Publisher<String> returnsLatePublisher() {
            Thread.sleep(400)
            Mono.just("late")
        }

        @TimeLimit("100ms")
        CompletableFuture<String> throwsAfter(long millis) {
            Thread.sleep(millis)
            throw new IllegalArgumentException("thrown")
        }

        @TimeLimit("100ms")
        Publisher<String> throwsAfterPublisher(long millis) {
            Thread.sleep(millis)
            throw new IllegalArgumentException("thrown")
        }

        @TimeLimit("5s")
        CompletableFuture<String> fails() {
            CompletableFuture.failedFuture(new IllegalArgumentException("bad"))
        }

        @TimeLimit("200ms")
        Publisher<String> stalls() {
            Flux.concat(Flux.just("one", "two"), Flux.<String> never()).doOnCancel { cancelled.set(true) }
        }

        @TimeLimit("50ms")
        Publisher<String> failsWhenCancelled() {
            { Subscriber<String> subscriber ->
                subscriber.onSubscribe(new Subscription() {
                    @Override
                    void request(long n) {
                    }

                    @Override
                    void cancel() {
                        subscriber.onError(new IllegalStateException("cancelled"))
                    }
                })
            } as Publisher<String>
        }

        @TimeLimit("5s")
        Publisher<String> failsInTime() {
            Mono.error(new IllegalArgumentException("in time"))
        }

        @TimeLimit("1s")
        String onItsThread() {
            "never"
        }

        @TimeLimit("soon")
        CompletableFuture<String> noTime() {
            CompletableFuture.completedFuture("never")
        }

        @Retryable(attempts = "3", delay = "10ms")
        @TimeLimit("300ms")
        CompletableFuture<String> retried() {
            int attempt = attempts.incrementAndGet()
            attempt < 3 ? new CompletableFuture<String>() : CompletableFuture.completedFuture("attempt " + attempt)
        }

        @TimeLimit("100ms")
        @Bulkhead(maxConcurrent = "1")
        CompletableFuture<String> limitedInBulkhead() {
            CompletableFuture<String> work = new CompletableFuture<>()
            limitedInBulkhead.add(work)
            work
        }

        @TimeLimit("30s")
        @Bulkhead(name = "cancelled", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> cancelled() {
            CompletableFuture<String> work = new CompletableFuture<>()
            cancelledCalls.add(work)
            work
        }

        @Bulkhead(name = "withdrawn", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> holdsWithdrawn() {
            CompletableFuture<String> work = new CompletableFuture<>()
            holdsWithdrawn.add(work)
            work
        }

        @TimeLimit("150ms")
        @Bulkhead(name = "withdrawn", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> withdrawn() {
            withdrawnCalls.incrementAndGet()
            CompletableFuture.completedFuture("called")
        }

        @TimeLimit("30s")
        @Bulkhead(name = "withdrawn", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> withdrawnByCaller() {
            withdrawnCalls.incrementAndGet()
            CompletableFuture.completedFuture("called")
        }

        @Bulkhead(name = "withdrawn", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> withdrawnWithoutLimit() {
            withdrawnCalls.incrementAndGet()
            CompletableFuture.completedFuture("called")
        }

        final List<CompletableFuture<Object>> work = new CopyOnWriteArrayList<>()

        @TimeLimit("100ms")
        CompletionStage<Object> uncancellableWork() {
            CompletableFuture<Object> future = new CompletableFuture<>()
            work.add(future)
            future.minimalCompletionStage()
        }

        @TimeLimit("100ms")
        CompletionStage<String> uncancellable() {
            new CompletableFuture<String>().minimalCompletionStage()
        }

        @Bulkhead(name = "limited-place", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> holdsPlace() {
            CompletableFuture<String> work = new CompletableFuture<>()
            holdsPlace.add(work)
            work
        }

        @TimeLimit("150ms")
        @Bulkhead(name = "limited-place", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> limitedPlace() {
            CompletableFuture<String> work = new CompletableFuture<>()
            limitedPlace.add(work)
            work
        }
    }

    interface Answers {
        CompletableFuture<String> answer()
    }

    @Singleton
    @Recoverable(api = Answers)
    static class Slow implements Answers {
        @Override
        @TimeLimit("100ms")
        CompletableFuture<String> answer() {
            new CompletableFuture<String>()
        }
    }

    @Singleton
    @Fallback
    static class Quick implements Answers {
        @Override
        CompletableFuture<String> answer() {
            CompletableFuture.completedFuture("fallback")
        }
    }
}
