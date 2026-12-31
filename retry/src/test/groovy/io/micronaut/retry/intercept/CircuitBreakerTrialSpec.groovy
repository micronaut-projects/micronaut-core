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
import io.micronaut.context.annotation.Requires
import io.micronaut.retry.CircuitBreakerGuard
import io.micronaut.retry.CircuitBreakerOperations
import io.micronaut.retry.CircuitBreakerPolicy
import io.micronaut.retry.CircuitBreakerRegistry
import io.micronaut.retry.CircuitState
import io.micronaut.retry.annotation.CircuitBreaker
import io.micronaut.retry.exception.CircuitOpenException
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * What the calls of an open circuit without a rolling window fail with, and the single trial call
 * of a half-open one.
 */
class CircuitBreakerTrialSpec extends Specification {

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
        'spec.name'                                  : 'CircuitBreakerTrialSpec',
        'micronaut.retry.circuit-breakers.trial.reset': '1s'
    ])
    @AutoCleanup("shutdownNow")
    ExecutorService executor = Executors.newFixedThreadPool(20)
    CircuitBreakerRegistry registry = context.getBean(CircuitBreakerRegistry)
    TrialService service = context.getBean(TrialService)
    PollingConditions conditions = new PollingConditions(timeout: 5)

    void "a call of the open circuit exposes the original exception only if throwWrappedException is set: #method"() {
        when: "the call that opens the circuit fails with its own exception"
        service."$method"()

        then:
        thrown(IllegalStateException)

        when:
        service."$method"()

        then:
        RuntimeException e = thrown()
        e.class == type
        e.cause?.class == cause
        e.message.contains("secret") == exposed

        where:
        method        | type                  | cause                 | exposed
        'byDefault'   | CircuitOpenException  | null                  | false
        'wrapped'     | CircuitOpenException  | IllegalStateException | true
        'original'    | IllegalStateException | null                  | true
    }

    void "one of many concurrent calls passes a half-open circuit: #kind"() {
        given:
        Closure<String> call = caller(kind)
        halfOpen(call)
        CountDownLatch release = new CountDownLatch(1)
        service.release = release
        service.calls.set(0)

        when:
        List<Future<String>> futures = (1..20).collect { executor.submit({ call() } as Callable<String>) }

        then: "the other calls fail while the trial call is still running"
        conditions.eventually {
            assert futures.count { it.done } == 19
        }
        service.calls.get() == 1

        when:
        release.countDown()
        List<Object> results = futures.collect {
            try {
                it.get(5, TimeUnit.SECONDS)
            } catch (ExecutionException e) {
                e.cause.class
            }
        }

        then:
        results.count("ok") == 1
        results.count(CircuitOpenException) == 19

        and: "its success closed the circuit"
        registry.findState("trial").get() == CircuitState.CLOSED
        call() == "ok"

        where:
        kind << ['annotated', 'reactive', 'programmatic', 'guard']
    }

    void "a publisher that is never subscribed does not take the trial call"() {
        given:
        halfOpen(caller('reactive'))

        when:
        service.reactive()

        then:
        Mono.from(service.reactive()).block() == "ok"
        registry.findState("trial").get() == CircuitState.CLOSED
    }

    void "a trial call without an outcome is replaced after the reset timeout, and only the first outcome counts"() {
        given:
        halfOpen(caller('annotated'))
        CircuitBreakerGuard guard = registry.guard("trial")

        when:
        CircuitBreakerGuard.Permit slow = guard.acquire()
        guard.acquire()

        then:
        thrown(CircuitOpenException)

        when:
        CircuitBreakerGuard.Permit next = null
        conditions.eventually {
            assert (next = guard.acquire()) != null
        }

        then:
        guard.state == CircuitState.HALF_OPEN

        when:
        slow.onSuccess()

        then:
        guard.state == CircuitState.CLOSED

        when: "the replacement fails once the circuit is closed"
        next.onFailure(new IllegalStateException("late"))

        then:
        guard.state == CircuitState.CLOSED
    }

    void "a slow trial call is not retried after its replacement closed the circuit"() {
        given:
        halfOpen(caller('annotated'))
        CircuitBreakerGuard guard = registry.guard("trial")
        service.release = new CountDownLatch(1)
        service.failure = new IllegalStateException("slow")
        service.calls.set(0)

        when:
        Future<String> slow = executor.submit({ service.annotated() } as Callable<String>)
        conditions.eventually {
            assert service.calls.get() == 1
        }
        conditions.eventually {
            guard.acquire().onSuccess()
        }

        then:
        guard.state == CircuitState.CLOSED

        when:
        service.release.countDown()
        slow.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.message == "slow"
        service.calls.get() == 1
        guard.state == CircuitState.CLOSED
    }

    void "releasing a replaced trial call does not give the permit of its replacement away"() {
        given:
        halfOpen(caller('annotated'))
        CircuitBreakerGuard guard = registry.guard("trial")
        CircuitBreakerGuard.Permit slow = guard.acquire()
        CircuitBreakerGuard.Permit next = null
        conditions.eventually {
            assert (next = guard.acquire()) != null
        }

        when:
        slow.release()
        guard.acquire()

        then:
        thrown(CircuitOpenException)

        when:
        next.release()

        then:
        guard.acquire() != null
    }

    void "a call that started before the circuit opened does not decide the half-open circuit"() {
        given:
        CircuitBreakerGuard guard = registry.guard("trial")
        CircuitBreakerGuard.Permit staleSuccess = guard.acquire()
        CircuitBreakerGuard.Permit staleFailure = guard.acquire()
        halfOpen(caller('annotated'))

        when:
        staleSuccess.onSuccess()
        staleFailure.onFailure(new IllegalStateException("stale"))

        then:
        guard.state == CircuitState.HALF_OPEN
        registry.findSnapshot("trial").get().openedCount() == 1
    }

    void "a trial call that ends without an outcome gives its permit back: #description"() {
        given:
        halfOpen(caller('annotated'))
        CircuitBreakerGuard guard = registry.guard("trial")

        when:
        end.call(guard, service)

        then: "at once, and the circuit is still half-open"
        guard.state == CircuitState.HALF_OPEN
        guard.acquire().onSuccess()
        guard.state == CircuitState.CLOSED

        where:
        description           | end
        'released'            | { g, s -> g.acquire().release() }
        'an uncaptured error' | { g, s ->
            s.failure = new AssertionError("not captured")
            try {
                s.annotated()
            } catch (AssertionError ignored) {
            }
        }
        'an excluded exception' | { g, s ->
            s.failure = new UnsupportedOperationException("excluded")
            try {
                s.annotated()
            } catch (UnsupportedOperationException ignored) {
            }
        }
        'a cancelled publisher' | { g, s -> Mono.from(s.never()).subscribe().dispose() }
        'a cancelled stage'     | { g, s -> s.pending().toCompletableFuture().cancel(false) }
    }

    void "a failed trial call opens the circuit again"() {
        given:
        halfOpen(caller('annotated'))
        service.failure = new IllegalStateException("still down")
        service.calls.set(0)

        when:
        service.annotated()

        then:
        thrown(IllegalStateException)
        registry.findState("trial").get() == CircuitState.OPEN
        registry.findSnapshot("trial").get().openedCount() == 2

        and: "without a retry"
        service.calls.get() == 1
    }

    private Closure<String> caller(String kind) {
        switch (kind) {
            case 'annotated':
                return { service.annotated() }
            case 'reactive':
                return { Mono.from(service.reactive()).block() }
            case 'programmatic':
                CircuitBreakerOperations operations = registry.circuitBreaker("trial", CircuitBreakerPolicy.builder()
                    .maxAttempts(1).delay(Duration.ofMillis(1)).resetTimeout(Duration.ofSeconds(1)).build())
                return { operations.execute({ service.body() } as Supplier<String>) }
            default:
                CircuitBreakerGuard guard = registry.guard("trial")
                return {
                    CircuitBreakerGuard.Permit permit = guard.acquire()
                    try {
                        String result = service.body()
                        permit.onSuccess()
                        return result
                    } catch (RuntimeException e) {
                        permit.onFailure(e)
                        throw e
                    }
                }
        }
    }

    private void halfOpen(Closure<String> call) {
        service.failure = new IllegalStateException("down")
        try {
            call()
        } catch (IllegalStateException ignored) {
        }
        assert registry.findState("trial").get() == CircuitState.OPEN
        service.failure = null
        conditions.eventually {
            assert registry.findState("trial").get() == CircuitState.HALF_OPEN
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "CircuitBreakerTrialSpec")
    static class TrialService {
        final AtomicInteger calls = new AtomicInteger()
        volatile Throwable failure
        volatile CountDownLatch release

        String body() {
            calls.incrementAndGet()
            release?.await(5, TimeUnit.SECONDS)
            if (failure != null) {
                throw failure
            }
            return "ok"
        }

        @CircuitBreaker(name = "trial", attempts = "1", delay = "1ms", excludes = UnsupportedOperationException)
        String annotated() {
            body()
        }

        @CircuitBreaker(name = "trial", attempts = "1", delay = "1ms")
        Publisher<String> never() {
            Mono.never()
        }

        @CircuitBreaker(name = "trial", attempts = "1", delay = "1ms")
        CompletionStage<String> pending() {
            new CompletableFuture<String>()
        }

        @CircuitBreaker(name = "trial", attempts = "1", delay = "1ms")
        Publisher<String> reactive() {
            Mono.fromCallable { body() }
        }

        @CircuitBreaker(attempts = "1", delay = "1ms")
        String byDefault() {
            throw new IllegalStateException("secret")
        }

        @CircuitBreaker(attempts = "1", delay = "1ms", throwWrappedException = true)
        String wrapped() {
            throw new IllegalStateException("secret")
        }

        @CircuitBreaker(attempts = "1", delay = "1ms", throwWrappedException = false)
        String original() {
            throw new IllegalStateException("secret")
        }
    }
}
