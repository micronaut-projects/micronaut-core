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
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.DefaultBeanContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.EachBean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.PropertySource
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.qualifiers.Qualifiers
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
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier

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

    void "an attempt that goes on after its limit goes through all the advice inside it, and so does the next one"() {
        given:
        ApplicationContext context = start()
        ChainCalls calls = context.getBean(ChainCalls)
        DeferredInterceptor deferred = context.getBean(DeferredInterceptor)
        CountedInterceptor counted = context.getBean(CountedInterceptor)

        when: "advice inside the limit has proceeded with neither the first attempt nor the second"
        CompletableFuture<String> retried = calls.deferredAttempts()

        then:
        conditions.eventually {
            assert deferred.deferred.size() == 2
        }

        when: "it proceeds with both"
        deferred.deferred.each { it.run() }

        then:
        retried.get(5, TimeUnit.SECONDS) == "deferred"
        counted.calls.get() == 2

        cleanup:
        context.close()
    }

    void "a subscriber that waited is subscribed with the propagated context of its own"() {
        given:
        ApplicationContext context = start('micronaut.propagation': mode)
        ChainCalls calls = context.getBean(ChainCalls)
        calls.holdsContext()

        when: "a subscriber waits with a context of its own, and the call it waits for leaves with another"
        CompletableFuture<String> waits = PropagatedContext.getOrEmpty().plus(new Subscriber("waits"))
            .propagate({ Mono.from(calls.context()).toFuture() } as Supplier)
        PropagatedContext.getOrEmpty().plus(new Subscriber("leaves"))
            .propagate({ calls.holdsContext[0].complete("left") } as Supplier)

        then: "what the publisher does when it is subscribed sees that of the subscriber"
        waits.get(5, TimeUnit.SECONDS) == "waits"

        cleanup:
        context.close()

        where:
        mode << ["thread-local", "scoped-value"]
    }

    void "a limit read from the configuration follows a refresh"() {
        given:
        ApplicationContext context = start('spec.refreshed': true, 'chain.refreshed': 1)
        Refreshed refreshed = context.getBean(Refreshed)

        expect:
        !refreshed.one().done
        failure(refreshed.two()) instanceof BulkheadFullException
        !refreshed.unnamed().done
        failure(refreshed.unnamed()) instanceof BulkheadFullException

        when:
        context.environment.addPropertySource(PropertySource.of("refreshed", ['chain.refreshed': 2], Integer.MAX_VALUE))
        context.environment.refresh()

        then: "the methods of the name agree still, on the new number"
        !refreshed.two().done
        !refreshed.one().done
        failure(refreshed.two()) instanceof BulkheadFullException
        context.getBean(BulkheadRegistry).findSnapshot("chain-refreshed").get().maxConcurrent() == 2

        and:
        !refreshed.unnamed().done
        !refreshed.unnamed().done
        failure(refreshed.unnamed()) instanceof BulkheadFullException

        cleanup:
        context.close()
    }

    void "a limit that comes back with the configuration does not bring back the bulkhead it had"() {
        given:
        ApplicationContext context = start('spec.refreshed': true, 'chain.refreshed': 1)
        Refreshed refreshed = context.getBean(Refreshed)
        Client first = context.getBean(Client, Qualifiers.byName("first"))
        Client second = context.getBean(Client, Qualifiers.byName("second"))

        expect: "two beans of a class that declare the same share a bulkhead"
        !refreshed.unnamed().done
        failure(refreshed.unnamed()) instanceof BulkheadFullException
        !first.send().done
        failure(second.send()) instanceof BulkheadFullException

        when: "the number changes, which one of the beans is called with"
        limit(context, 2)

        then:
        !refreshed.unnamed().done
        !first.send().done

        when: "it changes back while the calls run on"
        limit(context, 1)

        then:
        !refreshed.unnamed().done
        failure(refreshed.unnamed()) instanceof BulkheadFullException
        !first.send().done
        failure(second.send()) instanceof BulkheadFullException

        when: "a refresh leaves the number as it is"
        limit(context, 1)

        then: "the bulkhead stays"
        failure(refreshed.unnamed()) instanceof BulkheadFullException
        failure(first.send()) instanceof BulkheadFullException
        failure(second.send()) instanceof BulkheadFullException

        cleanup:
        context.close()
    }

    void "a method that the configuration changes while its call chooses finds the bulkhead of the new one full, and leaves none of the old"() {
        given: "a method of a, which has a wait and only a call tells of, and a full bulkhead of another name"
        ApplicationContext context = start('spec.moved': true, 'moved.name': 'a', 'moved.number': 1, 'moved.wait': '30s')
        Moved moved = context.getBean(Moved)
        moved.full()
        ExecutableMethod<?, ?> executable = context.getBeanDefinition(Moved).getRequiredMethod("moved")
        int reads = 0
        ExecutableMethod<?, ?> called = Stub(ExecutableMethod) {
            getDeclaringType() >> executable.declaringType
            getMethodName() >> executable.methodName
            getAnnotation(Bulkhead) >> executable.getAnnotation(Bulkhead)
            getCachedUnevaluatedValue(_, _) >> {
                BulkheadPlan plan = BulkheadPlan.of(executable, context.conversionService)
                if (++reads == 1) {
                    // after the methods before it were read
                    supply(context, ['moved.name': 'moved-full', 'moved.number': 1, 'moved.wait': '0s'])
                }
                plan
            }
        }
        MethodInvocationContext<Object, Object> call = Stub(MethodInvocationContext) {
            hasStereotype(Bulkhead) >> true
            getTarget() >> moved
            getExecutableMethod() >> called
            getDeclaringType() >> executable.declaringType
            getMethodName() >> executable.methodName
            getReturnType() >> executable.returnType
            proceed(_) >> new CompletableFuture<String>()
        }

        when:
        CompletableFuture<String> refused = context.getBean(BulkheadInterceptor).intercept(call)

        then: "it does not wait, as the new plan has no wait"
        refused.done
        failure(refused) instanceof BulkheadFullException
        named(context.getBean(BulkheadRegistry)) == ["moved-full"] as Set

        cleanup:
        context.close()
    }

    void "a method follows the name and the number the configuration gives it, #description"() {
        given: "a method whose name and number are configured, and one of a bulkhead that is full"
        ApplicationContext context = start(['spec.moved': true] + steps[0].config.findAll { it.value != null })
        Moved moved = context.getBean(Moved)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        expect:
        !moved.full().done
        steps.eachWithIndex { step, i ->
            if (i > 0) {
                supply(context, step.config.collectEntries { [it.key, it.value == null ? "none" : it.value] })
            }
            if (step.config['moved.name'] && step.places >= 0) {
                assert registry.findSnapshot(step.config['moved.name']).get().maxConcurrent() == step.config['moved.number']
            }
            if (step.places < 0) {
                assert !(failure(moved.moved()) instanceof BulkheadFullException)
            } else {
                step.places.times { assert !moved.moved().done }
                assert failure(moved.moved()) instanceof BulkheadFullException
            }
            assert named(registry) == step.names
        }

        cleanup:
        context.close()

        where: "each step has the places that are free after it, less than none where the method cannot be called"
        description                                      | steps
        "a number there after the start, and another"    | [step("a", null, -1, []), step("a", 1, 1), step("a", 2, 2)]
        "a number that goes and comes back"              | [step("a", 1, 1), step("a", null, -1), step("a", 1, 0)]
        "a number and back"                              | [step("a", 1, 1), step("a", 2, 2), step("a", 1, 1)]
        "no name, a number and back"                     | [step("", 1, 1), step("", 2, 2), step("", 1, 1)]
        "no name, a number that goes and comes back"     | [step("", 1, 1), step("", null, -1), step("", 1, 0)]
        "a name and back"                                | [step("a", 1, 1), step("b", 1, 1), step("a", 1, 1)]
        "a name, with another number, and back"          | [step("a", 1, 1), step("b", 2, 2), step("a", 1, 1)]
        "no name to a full one and back"                 | [step("", 1, 1), step("moved-full", 1, 0), step("", 1, 1)]
        "a name to a full one and back"                  | [step("a", 1, 1), step("moved-full", 1, 0), step("a", 1, 1)]
        "a full one to no name"                          | [step("moved-full", 1, 0), step("", 1, 1)]
        "a name to none and back"                        | [step("a", 2, 2), step("", 2, 2), step("a", 2, 2)]
        "a disagreement and back"                        | [step("a", 1, 1), step("moved-full", 2, -2), step("a", 1, 1)]
        "a disagreement from the start that is settled"  | [step("moved-full", 2, -2), step("moved-full", 1, 0)]
        "nothing"                                        | [step("a", 1, 1), step("a", 1, 0), step("a", 1, 0)]
    }

    private static Map<String, Object> step(String name, Integer number, int places, List<String> names = [name]) {
        [config: ['moved.name': name, 'moved.number': number], places: places, names: ((names + "moved-full") - "") as Set]
    }

    private static Set<String> named(BulkheadRegistry registry) {
        registry.names.findAll { it in ["a", "b", "moved-full"] }
    }

    void "a method whose number cannot be read does not keep the others of its name from theirs, #description"() {
        given:
        ApplicationContext context = start(['spec.pair': true] + numbers(steps[0]))
        Pair pair = context.getBean(Pair)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        expect: "each step says how many calls of the second method find a place"
        steps.eachWithIndex { step, i ->
            if (i > 0) {
                supply(context, numbers(step))
            }
            if (step[2] < 0) {
                assert failure(pair.two()) instanceof IllegalStateException
            } else {
                step[2].times { assert !pair.two().done }
                assert failure(pair.two()) instanceof BulkheadFullException
                assert registry.findSnapshot("chain-pair").get().maxConcurrent() == step[1]
                assert (failure(pair.one()) instanceof BulkheadFullException) == (step[0] == step[1])
            }
        }

        cleanup:
        context.close()

        where:
        description                              | steps
        "which others change"                    | [[1, 1, 1], ["none", 2, 2], [2, 2, 0]]
        "which others do not"                    | [[1, 1, 1], ["none", 1, 0], [1, 1, 0]]
        "which disagreed before"                 | [[1, 2, -1], ["none", 2, 2]]
        "which disagrees when it can be again"   | [[1, 1, 1], ["none", 2, 2], [1, 2, 0]]
        "which it could not from the start"      | [["none", 2, 2], [2, 2, 0], [3, 3, 3]]
    }

    private static Map<String, Object> numbers(List<?> step) {
        ['pair.one': step[0], 'pair.two': step[1]]
    }

    void "a publisher that is subscribed after the configuration changed takes a place of the bulkhead there is then"() {
        given:
        ApplicationContext context = start('spec.refreshed': true, 'chain.refreshed': 1)
        Publisher<String> held = context.getBean(Refreshed).reactive()

        when:
        CompletableFuture<String> first = Mono.from(held).toFuture()

        then:
        !first.done
        failure(Mono.from(held).toFuture()) instanceof BulkheadFullException

        when:
        limit(context, 2)

        then:
        !Mono.from(held).toFuture().done
        !Mono.from(held).toFuture().done
        failure(Mono.from(held).toFuture()) instanceof BulkheadFullException

        cleanup:
        context.close()
    }

    void "an equal method that cannot be read does not bring back the bulkhead they shared"() {
        given:
        ApplicationContext context = start('spec.siblings': true, 'siblings.first': 1, 'siblings.second': 1)
        Client first = context.getBean(Client, Qualifiers.byName("sibling-first"))
        Client second = context.getBean(Client, Qualifiers.byName("sibling-second"))

        expect:
        !first.send().done
        failure(second.send()) instanceof BulkheadFullException

        when:
        supply(context, ['siblings.first': 2, 'siblings.second': 'none'])

        then:
        !first.send().done

        when:
        supply(context, ['siblings.first': 1, 'siblings.second': 'none'])

        then:
        !first.send().done
        failure(first.send()) instanceof BulkheadFullException

        cleanup:
        context.close()
    }

    void "the registry follows the configuration before a method is called"() {
        given:
        ApplicationContext context = start('spec.moved': true, 'moved.name': 'a', 'moved.number': 1)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        when:
        supply(context, ['moved.name': 'b', 'moved.number': 3])

        then:
        named(registry) == ["b", "moved-full"] as Set
        registry.findSnapshot("a").empty
        registry.findSnapshot("b").get().maxConcurrent() == 3

        cleanup:
        context.close()
    }

    private static void supply(ApplicationContext context, Map<String, Object> values) {
        context.environment.addPropertySource(PropertySource.of("supplied", values, Integer.MAX_VALUE))
        context.environment.refresh()
    }

    void "the bulkhead of a bean that came after the start stays when another method is given another number"() {
        given: "a bean for each account, of which there is none at the start"
        ApplicationContext context = start('spec.refreshed': true, 'chain.refreshed': 1)
        context.registerSingleton(Account, new Account(), Qualifiers.byName("late"))
        PerAccount late = context.getBean(PerAccount, Qualifiers.byName("late"))

        expect:
        !late.call().done

        when:
        limit(context, 2)
        context.getBean(BulkheadRegistry).names

        then: "the call that runs has the one place"
        failure(late.call()) instanceof BulkheadFullException

        cleanup:
        context.close()
    }

    void "the bulkhead of a bean that came after the start stays when another method of its name gets another"() {
        given:
        ApplicationContext context = start('spec.moved': true, 'moved.name': 'chain-account', 'moved.number': 1)
        context.registerSingleton(Account, new Account(), Qualifiers.byName("late"))
        PerAccount late = context.getBean(PerAccount, Qualifiers.byName("late"))
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        expect:
        !late.call().done

        when: "the method that was there at the start leaves the bulkhead"
        supply(context, ['moved.name': 'chain-other'])

        then: "the call that runs has the one place"
        registry.findSnapshot("chain-account").get().active() == 1
        failure(late.call()) instanceof BulkheadFullException
        !context.getBean(Moved).moved().done
        registry.names.containsAll(["chain-account", "chain-other"])

        cleanup:
        context.close()
    }

    void "a bean that came after the start follows the name and the number the configuration gives it"() {
        given:
        ApplicationContext context = start('account.name': 'chain-before', 'account.number': 1)
        context.registerSingleton(Account, new Account(), Qualifiers.byName("late"))
        PerAccount late = context.getBean(PerAccount, Qualifiers.byName("late"))
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        expect:
        !late.configured().done
        failure(late.configured()) instanceof BulkheadFullException

        when:
        supply(context, ['account.number': 2])

        then: "also in the registry, before a call"
        registry.findSnapshot("chain-before").get().maxConcurrent() == 2
        !late.configured().done
        !late.configured().done
        failure(late.configured()) instanceof BulkheadFullException

        when:
        supply(context, ['account.name': 'chain-after', 'account.number': 2])

        then:
        !registry.names.contains("chain-before")
        registry.names.contains("chain-after")
        !late.configured().done

        cleanup:
        context.close()
    }

    void "a bean that came after the start follows the configuration, #description"() {
        given:
        ApplicationContext context = start(configuration(before))
        context.registerSingleton(Account, new Account(), Qualifiers.byName("late"))
        PerAccount late = context.getBean(PerAccount, Qualifiers.byName("late"))
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        when: "its method is called"
        CompletableFuture<String> first = late.configured()

        then:
        first.done == (before.number == "none")

        when: "the configuration changes"
        supply(context, configuration(after))

        then: "the registry knows of it without a call"
        registry.names.findAll { it in ["archive", "other"] } == names as Set
        !after.name || registry.findSnapshot(after.name).get().maxConcurrent() == after.number

        and: "the next calls go by it"
        after.number == "none"
            ? failure(late.configured()).message.contains("[none]")
            : (1..after.number).every { !late.configured().done }
        after.number == "none" || failure(late.configured()) instanceof BulkheadFullException

        cleanup:
        context.close()

        where:
        description                       | before                            | after                        | names
        "from none to a name"             | [name: "", number: 1]             | [name: "archive", number: 1] | ["archive"]
        "from none to another number"     | [name: "", number: 1]             | [name: "", number: 2]        | []
        "from a name to none"             | [name: "archive", number: 1]      | [name: "", number: 1]        | []
        "to another name"                 | [name: "archive", number: 1]      | [name: "other", number: 1]   | ["other"]
        "to another number"               | [name: "archive", number: 1]      | [name: "archive", number: 2] | ["archive"]
        "to a number that cannot be read" | [name: "archive", number: 1]      | [name: "", number: "none"]   | ["archive"]
        "from one that cannot be read"    | [name: "archive", number: "none"] | [name: "archive", number: 1] | ["archive"]
        "from none that cannot be read"   | [name: "", number: "none"]        | [name: "", number: 1]        | []
    }

    private static Map<String, Object> configuration(Map<String, Object> bulkhead) {
        ['account.name': bulkhead.name, 'account.number': bulkhead.number]
    }

    void "a call of a method whose bulkhead was chosen takes no lock, #description"() {
        given:
        ApplicationContext context = start('spec.moved': true, 'moved.name': name, 'moved.number': 2, 'account.name': name, 'account.number': 2)
        context.registerSingleton(Account, new Account(), Qualifiers.byName("late"))
        Moved moved = context.getBean(Moved)
        PerAccount late = context.getBean(PerAccount, Qualifiers.byName("late"))
        chosen(moved, late)

        when: "another call goes on while this thread holds the lock"
        context.getBean(NamedBulkheads).lock().lock()
        boolean done = CompletableFuture.supplyAsync { chosen(moved, late).done }.get(5, TimeUnit.SECONDS)

        then: "it has the second place"
        !done

        cleanup:
        context.getBean(NamedBulkheads).lock().unlock()
        context.close()

        where:
        description                                           | name      | chosen
        "with a name"                                         | "archive" | { m, l -> m.moved() }
        "without a name"                                      | ""        | { m, l -> m.moved() }
        "with a name, of a bean that came after the start"    | "archive" | { m, l -> l.configured() }
        "without a name, of a bean that came after the start" | ""        | { m, l -> l.configured() }
    }

    void "a random name of a method that has an expression elsewhere stays the same"() {
        when:
        ApplicationContext context = CompletableFuture.supplyAsync { start('spec.drawn': true) }.get(20, TimeUnit.SECONDS)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)
        Set<String> names = registry.names

        then:
        !context.getBean(Drawn).drawn().done
        failure(context.getBean(Drawn).drawn()) instanceof BulkheadFullException
        names.any { it.startsWith("drawn-") }
        registry.names == names

        cleanup:
        context?.close()
    }

    void "a method is recorded once, whether the start or its first call tells of it"() {
        given:
        ApplicationContext context = start('spec.moved': true, 'moved.name': 'chain-moved', 'moved.number': 1)
        NamedBulkheads bulkheads = context.getBean(NamedBulkheads)
        int before = bulkheads.@declared.size()

        when:
        context.getBean(Moved).moved()

        then:
        bulkheads.@declared.size() == before

        when:
        ["late", "later"].each {
            context.registerSingleton(Account, new Account(), Qualifiers.byName(it))
            2.times { i -> context.getBean(PerAccount, Qualifiers.byName(it)).call() }
        }

        then: "one more for the method of both"
        bulkheads.@declared.size() == before + 1

        cleanup:
        context.close()
    }

    void "a bulkhead that has an expression is refused through the result of the method, of #method"() {
        given:
        ApplicationContext context = start('spec.expressions': true)
        Expressions expressions = context.getBean(Expressions)

        when:
        Throwable refused = result.call(expressions)

        then: "which names the method and says what to write"
        refused instanceof IllegalStateException
        refused.message.startsWith("@Bulkhead of ${Expressions.name}#$method: ")
        refused.message.contains("shared by its callers and takes no expression")
        refused.message.contains('placeholder, as in ${bulkhead.limit}')

        and: "the method is not called, and there is no bulkhead"
        expressions.calls.get() == 0
        !context.getBean(BulkheadRegistry).names.contains("chain-expressions")

        cleanup:
        context.close()

        where:
        method        | result
        "stage"       | { Expressions e -> failure(e.stage()) }
        "publisher"   | { Expressions e -> Flux.from(e.publisher("a")).materialize().blockLast().throwable }
        "synchronous" | { Expressions e -> thrownBy { e.synchronous() } }
    }

    private static Throwable thrownBy(Runnable call) {
        try {
            call.run()
            return null
        } catch (RuntimeException e) {
            return e
        }
    }

    void "a value whose placeholder has none fails the result and not the call, of #method"() {
        given:
        ApplicationContext context = start('spec.missing': true)

        expect:
        failure(context.getBean(Missing)."$method"()).message.contains("chain.missing")

        cleanup:
        context.close()

        where:
        method << ["bulkhead", "limited"]
    }

    private static void limit(ApplicationContext context, int limit) {
        context.environment.addPropertySource(PropertySource.of("refreshed", ['chain.refreshed': limit], Integer.MAX_VALUE))
        context.environment.refresh()
    }

    void "a call that was cancelled while its method ran leaves its place, where what the method returns cannot be cancelled"() {
        given:
        ApplicationContext context = start()
        ChainCalls calls = context.getBean(ChainCalls)
        BulkheadRegistry registry = context.getBean(BulkheadRegistry)

        when: "a call that waited is cancelled while its method is being called"
        calls.uncancellable()
        CompletableFuture<String> second = calls.uncancellable().toCompletableFuture()
        calls.uncancellable[0].complete("first")

        then:
        calls.returning.await(5, TimeUnit.SECONDS)

        when:
        second.cancel(false)
        calls.returns.countDown()

        then: "it holds its place until the work ends"
        registry.findSnapshot("chain-uncancellable").get().active() == 1

        when:
        conditions.eventually { assert calls.uncancellable.size() == 2 }
        calls.uncancellable[1].complete("second")

        then:
        conditions.eventually { assert registry.findSnapshot("chain-uncancellable").get().active() == 0 }

        cleanup:
        context.close()
    }

    void "beans of one class whose bulkheads declare different numbers do not share one"() {
        given:
        ApplicationContext context = start()
        Client narrow = context.getBean(Client, Qualifiers.byName("narrow"))
        Client wide = context.getBean(Client, Qualifiers.byName("wide"))

        expect:
        !narrow.send().done
        failure(narrow.send()) instanceof BulkheadFullException
        !wide.send().done
        !wide.send().done
        failure(wide.send()) instanceof BulkheadFullException

        cleanup:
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

    void "a bulkhead that has an expression is reported when the application starts, and once"() {
        given:
        Logger logger = (Logger) LoggerFactory.getLogger(NamedBulkheads)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        ApplicationContext context = start('spec.expressions': true)
        List<String> reported = appender.list*.formattedMessage

        then:
        ["stage", "publisher", "synchronous"].every { method ->
            reported.count { it.startsWith("@Bulkhead of ${Expressions.name}#$method: ") && it.contains("takes no expression") } == 1
        }

        when: "they are called, and the configuration changes"
        failure(context.getBean(Expressions).stage())
        supply(context, ['chain.other': 1])
        context.getBean(BulkheadRegistry).names

        then:
        appender.list.size() == reported.size()

        cleanup:
        logger.detachAppender(appender)
        context?.close()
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

    static record Subscriber(String name) implements PropagatedContextElement {
    }

    static class Client {
        CompletableFuture<String> send() {
            new CompletableFuture<String>()
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "BulkheadChainSpec")
    static class ClientFactory {
        @Singleton
        @Named("narrow")
        @Bulkhead(maxConcurrent = "1")
        Client narrow() {
            new Client()
        }

        @Singleton
        @Named("wide")
        @Bulkhead(maxConcurrent = "2")
        Client wide() {
            new Client()
        }
    }

    @Singleton
    @Requires(property = "spec.refreshed")
    static class Refreshed {
        @Bulkhead(name = "chain-refreshed", maxConcurrent = '${chain.refreshed}')
        CompletableFuture<String> one() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "chain-refreshed", maxConcurrent = '${chain.refreshed}')
        CompletableFuture<String> two() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "chain-refreshed-reactive", maxConcurrent = '${chain.refreshed}')
        Publisher<String> reactive() {
            Mono.never()
        }

        @Bulkhead(maxConcurrent = '${chain.refreshed}')
        CompletableFuture<String> unnamed() {
            new CompletableFuture<String>()
        }
    }

    static class Made {
        CompletableFuture<String> work() {
            new CompletableFuture<String>()
        }
    }

    @Factory
    @Requires(property = "spec.refreshed")
    static class RefreshedClientFactory {
        @Singleton
        @Named("first")
        @Bulkhead(maxConcurrent = '${chain.refreshed}')
        Client first() {
            new Client()
        }

        @Singleton
        @Named("second")
        @Bulkhead(maxConcurrent = '${chain.refreshed}')
        Client second() {
            new Client()
        }
    }

    @Singleton
    @Requires(property = "spec.drawn")
    static class Drawn {
        @Retryable(attempts = "#{1 + 1}", excludes = BulkheadFullException)
        @Bulkhead(name = 'drawn-${random.uuid}', maxConcurrent = "1")
        CompletableFuture<String> drawn() {
            new CompletableFuture<String>()
        }
    }

    static class Account {
    }

    @EachBean(Account)
    static class PerAccount {
        @Bulkhead(name = '${account.name:chain-configured}', maxConcurrent = '${account.number:1}')
        CompletableFuture<String> configured() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "chain-account", maxConcurrent = "1")
        CompletableFuture<String> call() {
            new CompletableFuture<String>()
        }
    }

    @Singleton
    @Requires(property = "spec.expressions")
    static class Expressions {
        final AtomicInteger calls = new AtomicInteger()

        int getNumber() {
            1
        }

        @Bulkhead(name = "chain-expressions", maxConcurrent = "#{this.number}")
        CompletableFuture<String> stage() {
            calls.incrementAndGet()
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "#{tenant}")
        Publisher<String> publisher(String tenant) {
            calls.incrementAndGet()
            Mono.just(tenant)
        }

        @Bulkhead(name = "chain-expressions", maxWait = "#{'1' + 's'}")
        String synchronous() {
            calls.incrementAndGet()
            "called"
        }
    }

    @Singleton
    @Requires(property = "spec.missing")
    static class Missing {
        @Bulkhead(maxConcurrent = '${chain.missing}')
        CompletableFuture<String> bulkhead() {
            new CompletableFuture<String>()
        }

        @TimeLimit('${chain.missing}')
        CompletableFuture<String> limited() {
            new CompletableFuture<String>()
        }
    }

    @Singleton
    @Requires(property = "spec.moved")
    static class Moved {
        @Bulkhead(name = "moved-full", maxConcurrent = "1")
        CompletableFuture<String> full() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = '${moved.name:}', maxConcurrent = '${moved.number}', maxWait = '${moved.wait:0s}')
        CompletableFuture<String> moved() {
            new CompletableFuture<String>()
        }
    }

    @Singleton
    @Requires(property = "spec.pair")
    static class Pair {
        @Bulkhead(name = "chain-pair", maxConcurrent = '${pair.one}')
        CompletableFuture<String> one() {
            new CompletableFuture<String>()
        }

        @Bulkhead(name = "chain-pair", maxConcurrent = '${pair.two}')
        CompletableFuture<String> two() {
            new CompletableFuture<String>()
        }
    }

    @Factory
    @Requires(property = "spec.siblings")
    static class SiblingFactory {
        @Singleton
        @Named("sibling-first")
        @Bulkhead(maxConcurrent = '${siblings.first}')
        Client first() {
            new Client()
        }

        @Singleton
        @Named("sibling-second")
        @Bulkhead(maxConcurrent = '${siblings.second}')
        Client second() {
            new Client()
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
        final List<CompletableFuture<String>> holdsContext = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> holdsAttempts = new CopyOnWriteArrayList<>()
        final List<CompletableFuture<String>> uncancellable = new CopyOnWriteArrayList<>()
        final CountDownLatch returning = new CountDownLatch(1)
        final CountDownLatch returns = new CountDownLatch(1)

        @Bulkhead(name = "chain-uncancellable", maxConcurrent = "1", maxWait = "10s")
        CompletionStage<String> uncancellable() {
            if (!uncancellable.empty) {
                returning.countDown()
                returns.await(5, TimeUnit.SECONDS)
            }
            CompletableFuture<String> work = new CompletableFuture<>()
            uncancellable.add(work)
            work.minimalCompletionStage()
        }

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

        @Deferred
        @Counted
        @Retryable(attempts = "1", delay = "1ms", includes = TimeLimitExceededException)
        @TimeLimit("300ms")
        CompletableFuture<String> deferredAttempts() {
            CompletableFuture.completedFuture("deferred")
        }

        @Bulkhead(name = "chain-context", maxConcurrent = "1", maxWait = "10s")
        CompletableFuture<String> holdsContext() {
            CompletableFuture<String> work = new CompletableFuture<>()
            holdsContext.add(work)
            work
        }

        @Bulkhead(name = "chain-context", maxConcurrent = "1", maxWait = "10s")
        Publisher<String> context() {
            Mono.fromCallable { PropagatedContext.getOrEmpty().find(Subscriber).map { it.name() }.orElse("none") }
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
