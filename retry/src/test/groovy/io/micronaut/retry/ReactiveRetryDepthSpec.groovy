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
package io.micronaut.retry

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.annotation.SingleResult
import io.micronaut.retry.annotation.Retryable
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

/**
 * The entry points of reactive retry with many retries. The delays run on Reactor's parallel
 * scheduler, whose threads have the JVM's default stack: {@value #RETRIES} retries overflow
 * stacks of several megabytes when the retries nest.
 */
class ReactiveRetryDepthSpec extends Specification {

    static final int RETRIES = 30_000
    static final Duration TIMEOUT = Duration.ofSeconds(30)

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(['spec.name': 'ReactiveRetryDepthSpec'])

    void "a reactive @Retryable method retried 30,000 times ends with its own value"() {
        given:
        FlakyService service = context.getBean(FlakyService)
        service.calls.set(0)

        expect:
        Mono.from(service.manyRetries()).block(TIMEOUT) == "ok"
        service.calls.get() == RETRIES + 1
    }

    void "a reactive @Retryable method with Integer.MAX_VALUE attempts retries"() {
        given:
        FlakyService service = context.getBean(FlakyService)
        service.calls.set(0)

        expect:
        Mono.from(service.unlimitedRetries()).block(TIMEOUT) == "ok"
        service.calls.get() == 3
    }

    void "a publisher retried 30,000 times by RetryOperations ends with its own outcome"() {
        given:
        RetryOperations operations = context.getBean(RetryOperationsFactory).createRetryOperations(
            RetryPolicy.builder().maxAttempts(RETRIES).delay(Duration.ZERO).build())
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            int n = calls.incrementAndGet()
            n > succeedAfter ? Mono.just("ok") : Mono.<String>error(new IllegalStateException("attempt " + n))
        } as Supplier<Publisher<String>>

        when:
        Object outcome
        try {
            outcome = Flux.from(operations.executePublisher(supplier)).blockLast(TIMEOUT)
        } catch (IllegalStateException e) {
            outcome = e.message
        }

        then:
        outcome == expected
        calls.get() == RETRIES + 1

        where:
        succeedAfter | expected
        RETRIES      | "ok"
        RETRIES + 1  | "attempt " + (RETRIES + 1)
    }

    void "a publisher of RetryOperations with Integer.MAX_VALUE attempts retries"() {
        given:
        RetryOperations operations = context.getBean(RetryOperationsFactory).createRetryOperations(
            RetryPolicy.builder().maxAttempts(Integer.MAX_VALUE).delay(Duration.ZERO).build())
        AtomicInteger calls = new AtomicInteger()
        Supplier<Publisher<String>> supplier = {
            calls.incrementAndGet() < 3 ? Mono.<String>error(new IllegalStateException("down")) : Mono.just("ok")
        } as Supplier<Publisher<String>>

        expect:
        Flux.from(operations.executePublisher(supplier)).blockLast(TIMEOUT) == "ok"
        calls.get() == 3
    }

    @Requires(property = "spec.name", value = "ReactiveRetryDepthSpec")
    @Singleton
    static class FlakyService {

        final AtomicInteger calls = new AtomicInteger()

        @Retryable(attempts = "30000", delay = "0ms")
        @SingleResult
        Publisher<String> manyRetries() {
            failUntil(RETRIES + 1)
        }

        @Retryable(attempts = "2147483647", delay = "0ms")
        @SingleResult
        Publisher<String> unlimitedRetries() {
            failUntil(3)
        }

        private Publisher<String> failUntil(int successfulCall) {
            int n = calls.incrementAndGet()
            n < successfulCall ? Mono.<String>error(new IllegalStateException("attempt " + n)) : Mono.just("ok")
        }
    }
}
