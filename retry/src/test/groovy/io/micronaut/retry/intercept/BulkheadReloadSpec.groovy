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
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.watch.BeanExecutableMethod
import io.micronaut.context.watch.ExecutableMethodChange
import io.micronaut.core.convert.ConversionService
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.retry.annotation.Bulkhead
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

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
        ApplicationContext context = ApplicationContext.run('spec.name': 'BulkheadReloadSpec')
        List<BeanExecutableMethod<Bulkhead>> made = ["one", "two", "three"].collect { madeBy(context, it) }

        expect:
        !send(made[0]).done

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[1]], [], [made[1]], false))

        then:
        named.findSnapshot("made").get().maxConcurrent() == 2
        !send(made[1]).done

        when: "a bean from before is called, and the method is edited again"
        failure(send(made[0])) instanceof IllegalStateException
        named.onChange(new ExecutableMethodChange<Bulkhead>([made[2]], [made[1]], [made[2]], false))

        then:
        named.findSnapshot("made").get().maxConcurrent() == 3
        !send(made[2]).done

        cleanup:
        context.close()
    }

    void "a bean from before a reload goes by the one of the methods of a factory that is declared as its own is"() {
        given: "the beans of a factory whose class a reload replaced"
        List<BeanExecutableMethod<Bulkhead>> before = generations()
        List<BeanExecutableMethod<Bulkhead>> after = generations()
        named.onChange(new ExecutableMethodChange<Bulkhead>(before, [], before, true))
        named.onChange(new ExecutableMethodChange<Bulkhead>(after, before, after, false))

        expect:
        named.declaration(before[i].method()).method.is(after[i].method())

        where:
        i << [0, 1]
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
     * What a factory makes, two of one class whose methods are declared otherwise.
     */
    private List<BeanExecutableMethod<Bulkhead>> generations() {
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
    @Singleton
    @Named("narrow")
    @Bulkhead(maxConcurrent = "1")
    Client narrow() {
        return new Client();
    }

    @Singleton
    @Named("wide")
    @Bulkhead(maxConcurrent = "2")
    Client wide() {
        return new Client();
    }
}
""")
        contexts << context
        Class<?> type = context.classLoader.loadClass("test.Client")
        ["narrow", "wide"].collect { name ->
            BeanDefinition<?> definition = context.getBeanDefinition(type, Qualifiers.byName(name))
            new BeanExecutableMethod<>(definition, definition.executableMethods.find { it.methodName == "work" })
        }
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

    private CompletableFuture<String> send(BeanExecutableMethod<Bulkhead> called) {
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

        @Singleton
        @Named("two")
        @Bulkhead(name = "made", maxConcurrent = "2")
        Made two() {
            new Made()
        }

        @Singleton
        @Named("three")
        @Bulkhead(name = "made", maxConcurrent = "3")
        Made three() {
            new Made()
        }
    }
}
