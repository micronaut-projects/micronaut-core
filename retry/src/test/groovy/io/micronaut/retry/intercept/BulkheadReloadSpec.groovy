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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.watch.BeanExecutableMethod
import io.micronaut.context.watch.ExecutableMethodChange
import io.micronaut.core.convert.ConversionService
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ExecutableMethod
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.retry.annotation.Bulkhead
import io.micronaut.retry.exception.BulkheadFullException
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * The bulkheads when a reload in development brings another generation of a class.
 */
class BulkheadReloadSpec extends AbstractTypeElementSpec {

    @Shared
    @AutoCleanup("shutdownNow")
    ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor()

    List<ApplicationContext> contexts = []
    NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, null)
    BulkheadInterceptor interceptor = new BulkheadInterceptor(ConversionService.SHARED, executor, executor, named, null)

    void cleanup() {
        contexts*.close()
    }

    void "a call of a bean from before a reload goes by what its method declares now, #description, where #told told of it"() {
        given:
        BeanExecutableMethod<Bulkhead> old = generation(before)
        BeanExecutableMethod<Bulkhead> edited = generation(after)
        if (told == "the watch") {
            named.onChange(new ExecutableMethodChange<Bulkhead>([old], [], [old], true))
        }

        expect:
        !send(old).done

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([edited], told == "the watch" ? [old] : [], [edited], false))

        then:
        named.names == names as Set

        and: "its calls have the places there are now, and do not wait where there is no wait now"
        (0..<places).every { !send(old).done }
        failure(send(old)).message.contains(refusal)

        and: "they are those of the edited method where the bulkhead has a name"
        names.empty || failure(send(edited)).message.contains(refusal)

        and: "the call declared nothing"
        named.names == names as Set
        named.@declared.size() == 1

        where:
        [description, before, after, places, names, refusal, told] << [
            ["another number", 'name = "edited", maxConcurrent = "1"', 'name = "edited", maxConcurrent = "2"', 2, ["edited"], "[edited]"],
            ["another name", 'name = "a", maxConcurrent = "1"', 'name = "b", maxConcurrent = "1"', 1, ["b"], "[b]"],
            ["another wait", 'name = "edited", maxConcurrent = "1", maxWait = "30s"', 'name = "edited", maxConcurrent = "1"', 0, ["edited"], "[edited]"],
            ["another number without a name", 'maxConcurrent = "1"', 'maxConcurrent = "2"', 2, [], "Edited#call"],
            ["a name", 'maxConcurrent = "1"', 'name = "edited", maxConcurrent = "1"', 1, ["edited"], "[edited]"],
            ["no name", 'name = "edited", maxConcurrent = "1"', 'maxConcurrent = "1"', 1, [], "Edited#call"],
            ["a number that cannot be read", 'name = "edited", maxConcurrent = "1"', 'name = "edited", maxConcurrent = "many"', 0, [], "maxConcurrent is [many]"],
            ["one that can be read", 'name = "edited", maxConcurrent = "1", maxWait = "0s"', 'name = "other", maxConcurrent = "3"', 3, ["other"], "[other]"]
        ].collectMany { row -> ["the watch", "a call"].collect { row + [it] } }
    }

    void "the edited method of a factory takes the place of the one that a call told of"() {
        given: "three generations of one bean, whose methods are equal"
        List<BeanExecutableMethod<Bulkhead>> made = (1..3).collect { factoryOf([edited: "name = \"made\", maxConcurrent = \"$it\""], Made.canonicalName)[0] }

        expect:
        !send(made[0]).done

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[1]], [], [made[1]], false))

        then:
        named.findSnapshot("made").get().maxConcurrent() == 2
        !send(made[1]).done

        and: "a bean from before is given the place that is left"
        !send(made[0]).done
        failure(send(made[0])).message.contains("[made]")

        when: "the method is edited again"
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[2]], [made[1]], [made[2]], false))

        then:
        named.findSnapshot("made").get().maxConcurrent() == 3
        !send(made[2]).done
        !send(made[0]).done
    }

    void "the method of a factory that is given another name takes the place of the one that a call told of, #description"() {
        given:
        List<BeanExecutableMethod<Bulkhead>> made = ["a", "b"].collect { factoryOf([edited: "name = \"$it\", maxConcurrent = \"1\""], Made.canonicalName, qualified)[0] }

        expect:
        !send(made[0]).done
        named.names == ["a"] as Set

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[1]], [], [made[1]], false))

        then: "the bean from before and the new one share the bulkhead"
        !send(made[1]).done
        failure(send(made[0])) instanceof BulkheadFullException
        named.names == ["b"] as Set
        named.@declared.size() == 1

        where:
        description           | qualified
        "with a qualifier"    | true
        "without a qualifier" | false
    }

    void "a bean that a call told of keeps its bulkhead when a like one is added that nothing but its bulkhead tells from it"() {
        given: "two beans of one class without a qualifier, both in the context"
        List<BeanExecutableMethod<Bulkhead>> made = siblings()
        BeanContext beanContext = Stub(BeanContext) {
            getBeanDefinitions(Made) >> { made*.definition() }
        }
        NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, beanContext)
        BulkheadInterceptor interceptor = new BulkheadInterceptor(ConversionService.SHARED, executor, executor, named, null)

        expect: "the first one holds its only place"
        !send(made[0], interceptor).done

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[1]], [], [made[1]], false))

        then: "and still does"
        failure(send(made[0], interceptor)).message.contains("[a]")
        named.names == ["a", "b"] as Set
        !send(made[1], interceptor).done
        failure(send(made[1], interceptor)).message.contains("[b]")
    }

    void "a bean whose first call comes while a like one is added keeps its bulkhead"() {
        given: "two beans of one class without a qualifier, both in the context"
        List<BeanExecutableMethod<Bulkhead>> made = siblings()
        BeanContext beanContext = Stub(BeanContext) {
            getBeanDefinitions(Made) >> { made*.definition() }
        }

        NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, beanContext)
        BulkheadInterceptor interceptor = new BulkheadInterceptor(ConversionService.SHARED, executor, executor, named, null)

        and: "a first call that has the lock as soon as the change lets go of it"
        CompletableFuture<String> first = null
        OvertakenLock lock = new OvertakenLock({ first = send(made[0], interceptor) })
        NamedBulkheads.getDeclaredField("lock").with { it.accessible = true; it.set(named, lock) }

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[1]], [], [made[1]], false))

        then: "the first one holds the only place of its own bulkhead"
        !first.done
        failure(send(made[0], interceptor)).message.contains("[a]")
        named.names == ["a", "b"] as Set
        !send(made[1], interceptor).done
    }

    void "a bean from before a reload goes by the one of the methods of a factory that is declared as its own is"() {
        given: "the beans of a factory whose class a reload replaced"
        List<BeanExecutableMethod<Bulkhead>> before = factoryOf(narrow: 'maxConcurrent = "1"', wide: 'maxConcurrent = "2"')
        List<BeanExecutableMethod<Bulkhead>> after = factoryOf(narrow: 'maxConcurrent = "1"', wide: 'maxConcurrent = "2"')
        named.onChange(new ExecutableMethodChange<Bulkhead>(before, [], before, true))
        named.onChange(new ExecutableMethodChange<Bulkhead>(after, before, after, false))

        expect:
        named.declaration(before[i].method()).method.is(after[i].method())

        where:
        i << [0, 1]
    }

    void "a bean from before a reload goes by the method of the factory that made it where the methods swap what they declare, #description"() {
        given:
        List<BeanExecutableMethod<Bulkhead>> before = factoryOf(narrow: 'maxConcurrent = "1"', wide: 'maxConcurrent = "2"', type)
        List<BeanExecutableMethod<Bulkhead>> after = factoryOf(narrow: 'maxConcurrent = "2"', wide: 'maxConcurrent = "1"', type)
        named.onChange(new ExecutableMethodChange<Bulkhead>(before, [], before, true))
        named.onChange(new ExecutableMethodChange<Bulkhead>(after, before, after, false))

        expect:
        !send(before[0]).done
        !send(before[0]).done
        failure(send(before[0])) instanceof BulkheadFullException

        and:
        !send(before[1]).done
        failure(send(before[1])) instanceof BulkheadFullException
        named.@declared.size() == 2

        where:
        description                              | type
        "of a class that was replaced too"       | null
        "of a class that is the same as before"  | Made.canonicalName
    }

    void "a method that a call told of stays when a bean of its class comes and goes"() {
        given:
        ApplicationContext context = ApplicationContext.run('spec.name': 'BulkheadReloadSpec')
        List<BeanExecutableMethod<Bulkhead>> made = ["one", "patient"].collect { madeBy(context, it) }

        expect:
        !send(made[1]).done

        when: "another bean with a method of the same name is added"
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[0]], [], [made[0]], false))

        then:
        named.findSnapshot("made").get().active() == 1

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([], [made[0]], [], false))

        then:
        named.findSnapshot("made").get().active() == 1

        cleanup:
        context.close()
    }

    void "a method that keeps no values and has another name each time does not hold up the start or a call"() {
        given:
        BeanExecutableMethod<Bulkhead> method = generation('name = "drawn", maxConcurrent = "1"')
        AtomicInteger reads = new AtomicInteger()
        ExecutableMethod<Object, Object> drawn = Stub(ExecutableMethod) {
            getMethodName() >> method.method().methodName
            getDeclaringType() >> method.method().declaringType
            getArgumentTypes() >> method.method().argumentTypes
            getReturnType() >> method.method().returnType
            getAnnotationNamesByStereotype(_) >> []
            getAnnotation(_) >> { Object type -> method.method().getAnnotation(Bulkhead) }
            getCachedUnevaluatedValue(_, _) >> { new BulkheadPlan("drawn-" + reads.incrementAndGet(), 1, 0) }
        }

        when:
        CompletableFuture<String> call = CompletableFuture.supplyAsync {
            named.onChange(new ExecutableMethodChange<Bulkhead>([new BeanExecutableMethod<>(method.definition(), drawn)], [], [], true))
            send(new BeanExecutableMethod<>(method.definition(), drawn))
        }.get(10, TimeUnit.SECONDS)

        then:
        !call.done
        CompletableFuture.supplyAsync { named.names }.get(10, TimeUnit.SECONDS).size() == 1

        when: "its plan is asked for"
        int before = reads.get()
        named.plan(named.declaration(drawn))

        then: "it is read five times, for all loops together"
        reads.get() - before == 5
    }

    void "a method whose number cannot be read any more is refused where another one has another name each time"() {
        given:
        int drawn = 0
        String number = "1"
        BeanExecutableMethod<Bulkhead> random = planned("random") { new BulkheadPlan("drawn-" + ++drawn, 1, 0) }
        BeanExecutableMethod<Bulkhead> configured = planned("configured") {
            if (number == "many") {
                throw new IllegalStateException("maxConcurrent is [many]")
            }
            new BulkheadPlan("configured", 1, 0)
        }
        named.onChange(new ExecutableMethodChange<Bulkhead>([random, configured], [], [random, configured], true))

        when: "it is so before the first call of the method"
        number = "many"
        named.plan(named.declaration(configured.method()))

        then:
        IllegalStateException e = thrown()
        e.message == "maxConcurrent is [many]"

        when:
        number = "1"

        then:
        named.plan(named.declaration(configured.method())).name() == "configured"
    }

    void "a method that a call told of stays when another one of its name goes"() {
        given:
        ApplicationContext context = ApplicationContext.run('spec.name': 'BulkheadReloadSpec')
        List<BeanExecutableMethod<Bulkhead>> made = ["one", "patient"].collect { madeBy(context, it) }
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[0]], [], [made[0]], true))

        expect:
        !send(made[1]).done

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([], [made[0]], [], false))

        then: "its call has the one place"
        named.findSnapshot("made").get().active() == 1

        cleanup:
        context.close()
    }

    /**
     * What the methods of a factory make, each of which has its name and what its bulkhead declares: of a class that is
     * replaced with the factory, or of another that stays.
     */
    private List<BeanExecutableMethod<Bulkhead>> factoryOf(Map<String, String> methods, String type = null, boolean qualified = true) {
        String made = type ?: "Client"
        ApplicationContext context = buildContext("""
package test;

import io.micronaut.context.annotation.Factory;
import io.micronaut.retry.annotation.Bulkhead;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

class Client {
    public CompletableFuture<String> work() {
        return new CompletableFuture<>();
    }
}

@Factory
class Clients {
${methods.collect { name, members -> """
    @Singleton
    ${qualified ? "@Named(\"$name\")" : ""}
    @Bulkhead($members)
    $made $name() {
        return new $made();
    }
""" }.join("")}
}
""")
        contexts << context
        Class<?> madeType = type ? Made : context.classLoader.loadClass("test.Client")
        methods.keySet().collect { name ->
            BeanDefinition<?> definition = context.getBeanDefinition(madeType, qualified ? Qualifiers.byName(name) : null)
            new BeanExecutableMethod<>(definition, definition.executableMethods.find { it.methodName == "work" })
        }
    }

    /**
     * What two methods of a factory make: of one class, and without a qualifier.
     */
    private List<BeanExecutableMethod<Bulkhead>> siblings() {
        ApplicationContext context = buildContext("""
package test;

import io.micronaut.context.annotation.Factory;
import io.micronaut.retry.annotation.Bulkhead;
import jakarta.inject.Singleton;
import $Made.canonicalName;

@Factory
class Siblings {
    @Singleton
    @Bulkhead(name = "a", maxConcurrent = "1")
    Made one() {
        return new Made();
    }

    @Singleton
    @Bulkhead(name = "b", maxConcurrent = "1")
    Made two() {
        return new Made();
    }
}
""")
        contexts << context
        context.getBeanDefinitions(Made)
            .collect { definition -> new BeanExecutableMethod<Bulkhead>(definition, definition.executableMethods.find { it.methodName == "work" }) }
            .sort { it.method().stringValue(Bulkhead, "name").get() }
    }

    /**
     * A method of a class of its own whose plan is made anew each time.
     */
    private BeanExecutableMethod<Bulkhead> planned(String name, Closure<BulkheadPlan> plan) {
        BeanExecutableMethod<Bulkhead> method = generation("name = \"$name\", maxConcurrent = \"1\"")
        ExecutableMethod<Object, Object> planned = Stub(ExecutableMethod) {
            getMethodName() >> name
            getDeclaringType() >> method.method().declaringType
            getArgumentTypes() >> method.method().argumentTypes
            getReturnType() >> method.method().returnType
            getAnnotationNamesByStereotype(_) >> []
            getAnnotation(_) >> { Object type -> method.method().getAnnotation(Bulkhead) }
            getCachedUnevaluatedValue(_, _) >> { plan() }
        }
        new BeanExecutableMethod<>(method.definition(), planned)
    }

    private static BeanExecutableMethod<Bulkhead> madeBy(ApplicationContext context, String name) {
        BeanDefinition<Made> definition = context.getBeanDefinition(Made, Qualifiers.byName(name))
        new BeanExecutableMethod<>(definition, definition.executableMethods.find { it.methodName == "work" })
    }

    private static Throwable failure(CompletableFuture<?> future) {
        try {
            future.get(5, TimeUnit.SECONDS)
            return null
        } catch (ExecutionException e) {
            return e.cause
        }
    }

    private CompletableFuture<String> send(BeanExecutableMethod<Bulkhead> called, BulkheadInterceptor interceptor = this.interceptor) {
        def bean = called.method().declaringType.getDeclaredConstructor().with { it.accessible = true; it.newInstance() }
        MethodInvocationContext<Object, Object> invocation = Stub(MethodInvocationContext) {
            hasStereotype(Bulkhead) >> true
            getTarget() >> bean
            getExecutableMethod() >> called.method()
            getDeclaringType() >> called.method().declaringType
            getMethodName() >> called.method().methodName
            getReturnType() >> called.method().returnType
            getCachedValue(_, _) >> { type, plan -> called.method().getCachedValue(type, plan) }
            proceed(_) >> new CompletableFuture<String>()
        }
        (CompletableFuture<String>) interceptor.intercept(invocation)
    }

    private BeanExecutableMethod<Bulkhead> generation(String members) {
        BeanDefinition<?> definition = buildBeanDefinition('test.Edited', """
package test;

import io.micronaut.retry.annotation.Bulkhead;
import jakarta.inject.Singleton;
import java.util.concurrent.CompletableFuture;

@Singleton
class Edited {
    @Bulkhead($members)
    CompletableFuture<String> call(Argument argument) {
        return new CompletableFuture<>();
    }
}

class Argument {
}
""")
        new BeanExecutableMethod<>(definition, definition.executableMethods.find { it.methodName == "call" })
    }

    static class Made {
        CompletableFuture<String> work() {
            new CompletableFuture<String>()
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "BulkheadReloadSpec")
    static class MadeFactory {
        @Singleton
        @Named("one")
        @Bulkhead(name = "made", maxConcurrent = "1")
        Made one() {
            new Made()
        }

        @Singleton
        @Named("patient")
        @Bulkhead(name = "made", maxConcurrent = "1", maxWait = "30s")
        Made patient() {
            new Made()
        }
    }

    /**
     * A lock that something else has once, the first time that it is free again.
     */
    private static class OvertakenLock extends ReentrantLock {
        private Closure<?> overtaking

        OvertakenLock(Closure<?> overtaking) {
            this.overtaking = overtaking
        }

        @Override
        void unlock() {
            super.unlock()
            Closure<?> now = heldByCurrentThread ? null : overtaking
            if (now != null) {
                overtaking = null
                now()
            }
        }
    }
}
