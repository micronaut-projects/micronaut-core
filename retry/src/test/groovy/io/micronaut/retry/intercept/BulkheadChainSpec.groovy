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

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.context.ApplicationContext
import io.micronaut.context.DefaultBeanContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.retry.BulkheadRegistry
import io.micronaut.retry.annotation.Bulkhead
import io.micronaut.retry.annotation.Retryable
import io.micronaut.retry.annotation.TimeLimit
import io.micronaut.retry.exception.BulkheadFullException
import io.micronaut.retry.exception.TimeLimitExceededException
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A bulkhead with the rest of the application around it: other advice, other beans, the executors and the start.
 */
class BulkheadChainSpec extends Specification {

    PollingConditions conditions = new PollingConditions(timeout: 5)

    private static ApplicationContext start(Map<String, Object> properties = [:]) {
        ApplicationContext.run(['spec.name': 'BulkheadChainSpec'] + properties)
    }

    private static Throwable failure(CompletableFuture<?> future) {
        try {
            future.get(5, TimeUnit.SECONDS)
            return null
        } catch (ExecutionException e) {
            return e.cause
        }
    }

    void "a bean that goes leaves the bulkhead of another bean that inherits the same method"() {
        given:
        ApplicationContext context = start()
        First first = context.getBean(First)
        Second second = context.getBean(Second)

        expect: "each bean has a bulkhead of its own"
        !first.inherited().done
        !second.inherited().done
        failure(first.inherited()) instanceof BulkheadFullException
        failure(second.inherited()) instanceof BulkheadFullException

        when: "a reload removes the first"
        ((DefaultBeanContext) context).notifyDefinitionChange([context.getBeanDefinition(First)], [])

        then: "the call of the second holds its place still, and the bulkhead of the first is gone"
        failure(second.inherited()) instanceof BulkheadFullException
        !first.inherited().done

        cleanup:
        context.close()
    }

    void "a bean whose class another bean extends takes its own bulkhead with it only"() {
        given:
        ApplicationContext context = start()
        First first = context.getBean(First)
        ExtendsFirst extending = context.getBean(ExtendsFirst)
        first.inherited()
        extending.inherited()

        when: "the bean of the subclass goes"
        ((DefaultBeanContext) context).notifyDefinitionChange([context.getBeanDefinition(ExtendsFirst)], [])

        then:
        failure(first.inherited()) instanceof BulkheadFullException
        !extending.inherited().done

        when: "the bean of the superclass goes"
        ((DefaultBeanContext) context).notifyDefinitionChange([context.getBeanDefinition(First)], [])

        then:
        failure(extending.inherited()) instanceof BulkheadFullException
        !first.inherited().done

        cleanup:
        context.close()
    }

    void "the bulkhead of what a factory made goes with it"() {
        given:
        ApplicationContext context = start()
        Made made = context.getBean(Made)

        expect:
        !made.work().done
        failure(made.work()) instanceof BulkheadFullException

        when: "the bean goes, whose class only the factory knew"
        ((DefaultBeanContext) context).notifyDefinitionChange([context.getBeanDefinition(Made)], [])

        then:
        !made.work().done

        cleanup:
        context.close()
    }

    void "a call whose wait cannot be ended by the scheduler is no longer in the line"() {
        given:
        ApplicationContext context = start('spec.refuses': true)
        RefusingScheduler scheduler = context.getBean(RefusingScheduler)
        ChainCalls calls = context.getBean(ChainCalls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)
        CompletableFuture<String> first = calls.queued()

        when: "the scheduler refuses the end of the wait of a second call"
        scheduler.refuses.set(true)
        scheduler.before = { }
        CompletableFuture<String> second = calls.queued()

        then:
        failure(second) instanceof RejectedExecutionException
        registry.findSnapshot("chain-queued").get().waiting() == 0

        when: "and that of a subscriber"
        Mono.from(calls.queuedPublisher()).block()

        then:
        thrown(RejectedExecutionException)
        registry.findSnapshot("chain-queued").get().waiting() == 0

        when: "the place is handed to a call before the scheduler refuses it"
        scheduler.before = { calls.queued[0].complete("one") }
        CompletableFuture<String> third = calls.queued()

        then: "it gives the place back"
        first.get(5, TimeUnit.SECONDS) == "one"
        failure(third) instanceof RejectedExecutionException
        with(registry.findSnapshot("chain-queued").get()) {
            active() == 0
            waiting() == 0
        }
        calls.queued.size() == 1

        cleanup:
        context.close()
    }

    void "a call whose limit the scheduler refuses fails, and its work is cancelled"() {
        given:
        ApplicationContext context = start('spec.refuses': true)
        ChainCalls calls = context.getBean(ChainCalls)
        context.getBean(RefusingScheduler).refuses.set(true)

        when:
        CompletableFuture<String> call = calls.limited()

        then:
        failure(call) instanceof RejectedExecutionException
        calls.limited[0].cancelled

        cleanup:
        context.close()
    }

    void "subscribers of one publisher at the same time each go through all the advice inside the bulkhead"() {
        given:
        ApplicationContext context = start()
        ChainCalls calls = context.getBean(ChainCalls)
        HeldInterceptor held = context.getBean(HeldInterceptor)
        CountedInterceptor counted = context.getBean(CountedInterceptor)
        Publisher<String> publisher = calls.advised()

        when: "a subscriber is inside the advice when a second one comes and passes it"
        CompletableFuture<String> first = CompletableFuture.supplyAsync { Mono.from(publisher).block() }
        held.entered.await(5, TimeUnit.SECONDS)
        String second = Mono.from(publisher).block()
        held.release.countDown()

        then:
        second == "advised"
        first.get(5, TimeUnit.SECONDS) == "advised"
        held.calls.get() == 2
        counted.calls.get() == 2

        cleanup:
        held.release.countDown()
        context.close()
    }

    void "an attempt that ran out of time while it was being called does not move the next one"() {
        given:
        ApplicationContext context = start()
        ChainCalls calls = context.getBean(ChainCalls)
        HeldInterceptor held = context.getBean(HeldInterceptor)
        CountedInterceptor counted = context.getBean(CountedInterceptor)

        when: "a call waits for the place of another, is called and stays in the advice past its limit"
        calls.holdsAttempts()
        CompletableFuture<String> retried = calls.attempts()
        calls.holdsAttempts[0].complete("left")

        then: "the next attempt waits for the place the first one has"
        held.entered.await(5, TimeUnit.SECONDS)
        conditions.eventually {
            assert context.getBean(BulkheadRegistry).findSnapshot("chain-attempts").get().waiting() == 1
        }

        when:
        held.release.countDown()

        then: "each of them went through the advice once"
        retried.get(5, TimeUnit.SECONDS) == "attempt"
        held.calls.get() == 2
        counted.calls.get() == 2

        cleanup:
        held.release.countDown()
        context.close()
    }

    void "a publisher that ended has given its place back before its subscriber is told"() {
        given:
        ApplicationContext context = start()
        ChainCalls calls = context.getBean(ChainCalls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        expect: "a call made on completion finds a place"
        Flux.from(calls.ends()).thenMany(Flux.defer { calls.ends() }).collectList().block() == ["ended"]

        and: "so does one made on failure"
        Flux.from(calls.fails()).onErrorResume(IllegalArgumentException) { calls.ends() }.collectList().block() == ["ended"]

        and: "and one made after a cancellation, each of which gave its place back once"
        Flux.from(calls.ends()).take(1).thenMany(Flux.defer { calls.ends() }).collectList().block() == ["ended"]
        registry.findSnapshot("chain-ends").get().active() == 0

        cleanup:
        context.close()
    }

    void "what is declared wrongly is reported when the application starts, before a bean is asked for"() {
        given:
        Logger logger = (Logger) LoggerFactory.getLogger(NamedBulkheads)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        ApplicationContext context = start('spec.wrong': true)
        List<String> reported = appender.list*.formattedMessage.findAll { it.contains("Wrong#") }

        then: "once each"
        reported.count { it.contains("The bulkhead [chain-wrong] runs") } == 1
        reported.count { it.contains("Wrong#many: maxConcurrent is [many]") } == 1

        cleanup:
        logger.detachAppender(appender)
        context?.close()
    }

    static class Inherited {
        @Bulkhead(maxConcurrent = "1")
        CompletableFuture<String> inherited() {
            new CompletableFuture<String>()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    @Bean(typed = First)
    static class First extends Inherited {
    }

    @Singleton
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    static class Second extends Inherited {
    }

    @Singleton
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    @Bean(typed = ExtendsFirst)
    static class ExtendsFirst extends First {
    }

    static class Made {
        CompletableFuture<String> work() {
            new CompletableFuture<String>()
        }
    }

    static class MadeByFactory extends Made {
    }

    @Factory
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    static class MadeFactory {
        @Singleton
        @Bulkhead(maxConcurrent = "1")
        Made made() {
            new MadeByFactory()
        }
    }

    @Singleton
    @Requires(property = "spec.wrong")
    static class Wrong {
        @Bulkhead(name = "chain-wrong", maxConcurrent = "1")
        void one() {
        }

        @Bulkhead(name = "chain-wrong", maxConcurrent = "2")
        void two() {
        }

        @Bulkhead(maxConcurrent = "many")
        void many() {
        }
    }

    @Singleton
    @Requires(property = "spec.refuses")
    @Named("scheduled")
    @Replaces(value = ExecutorService, named = "scheduled")
    @Bean(typed = [RefusingScheduler, ExecutorService, ScheduledExecutorService], preDestroy = "shutdown")
    static class RefusingScheduler extends ScheduledThreadPoolExecutor {
        final AtomicBoolean refuses = new AtomicBoolean()
        volatile Runnable before = { }

        RefusingScheduler() {
            super(1)
        }

        @Override
        ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            if (refuses.get()) {
                before.run()
                throw new RejectedExecutionException("refused")
            }
            super.schedule(command, delay, unit)
        }

        @Override
        def <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            super.schedule(callable, delay, unit)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    static class ChainCalls {
        final List<CompletableFuture<String>> queued = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> limited = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> holdsAttempts = new CopyOnWriteArrayList<>()

        @Bulkhead(name = "chain-queued", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> queued() {
            CompletableFuture<String> work = new CompletableFuture<>()
            queued.add(work)
            work
        }

        @Bulkhead(name = "chain-queued", maxConcurrent = "1", maxWait = "10s")
        Publisher<String> queuedPublisher() {
            Mono.just("queued")
        }

        @TimeLimit("10s")
        CompletableFuture<String> limited() {
            CompletableFuture<String> work = new CompletableFuture<>()
            limited.add(work)
            work
        }

        @Held
        @Counted
        @Bulkhead(maxConcurrent = "2")
        Publisher<String> advised() {
            Mono.just("advised")
        }

        @Bulkhead(name = "chain-attempts", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> holdsAttempts() {
            CompletableFuture<String> work = new CompletableFuture<>()
            holdsAttempts.add(work)
            work
        }

        @Held
        @Counted
        @Retryable(attempts = "1", delay = "1ms", includes = TimeLimitExceededException)
        @TimeLimit("1s")
        @Bulkhead(name = "chain-attempts", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> attempts() {
            CompletableFuture.completedFuture("attempt")
        }

        @Bulkhead(name = "chain-ends", maxConcurrent = "1")
        Publisher<String> ends() {
            Flux.just("ended")
        }

        @Bulkhead(name = "chain-ends", maxConcurrent = "1")
        Publisher<String> fails() {
            Flux.error(new IllegalArgumentException("bad"))
        }
    }
}
