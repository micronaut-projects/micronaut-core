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
package io.micronaut.inject.replacedcontextbean;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Parallel;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Order;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReplacedContextBeanTest {

    private static final List<String> CREATED = new CopyOnWriteArrayList<>();

    @BeforeEach
    void reset() {
        CREATED.clear();
    }

    @Test
    void contextBeanReplacedBySingletonIsNotCreated() {
        assertOnlyReplacementIsCreatedOnDemand("singleton");
    }

    @Test
    void contextBeanReplacedByPrototypeIsNotCreated() {
        assertOnlyReplacementIsCreatedOnDemand("prototype");
    }

    private static void assertOnlyReplacementIsCreatedOnDemand(String scope) {
        try (ApplicationContext context = run(Map.of("replacement", scope))) {
            // the scope is the replacement's: it is not created at startup
            assertEquals(List.of(), CREATED);
            Service service = context.getBean(Service.class);
            assertEquals(scope, service.name());
            assertEquals(List.of(scope), CREATED);
        }
    }

    @Test
    void contextBeanReplacedByContextBeanIsNotCreated() {
        try (ApplicationContext context = run(Map.of("replacement", "context"))) {
            assertEquals(List.of("context"), CREATED);
            assertEquals("context", context.getBean(Service.class).name());
        }
    }

    @Test
    void contextBeanIsCreatedWhenTheReplacementIsDisabled() {
        try (ApplicationContext context = run(Map.of())) {
            assertEquals(List.of("original"), CREATED);
            assertInstanceOf(OriginalService.class, context.getBean(Service.class));
        }
    }

    @Test
    void replacedContextEachBeanIsNotCreatedWhenItsConsumerIsCreatedFirst() {
        assertOnlyReplacementEachBeanIsCreated("early");
    }

    @Test
    void replacedContextEachBeanIsNotCreatedWhenItsConsumerIsCreatedLast() {
        assertOnlyReplacementEachBeanIsCreated("late");
    }

    private static void assertOnlyReplacementEachBeanIsCreated(String consumer) {
        try (ApplicationContext context = run(Map.of(
            "each-replacement", "all",
            "consumer", consumer,
            "replaced-context.sources.default.url", "x"))) {
            assertEquals(List.of("replacement-default"), CREATED);
            assertEquals("replacement-default", context.getBean(SourceConsumer.class).source().name());
        }
    }

    @Test
    void onlyTheContextEachBeanReplacedByNameIsNotCreated() {
        try (ApplicationContext context = run(Map.of(
            "each-replacement", "named",
            "replaced-context.sources.one.url", "x",
            "replaced-context.sources.two.url", "x"))) {
            assertEquals(List.of("original-two"), CREATED);
            assertEquals("replacement-one", context.getBean(Source.class, Qualifiers.byName("one")).name());
            assertEquals("original-two", context.getBean(Source.class, Qualifiers.byName("two")).name());
        }
    }

    @Test
    void contextEachBeanReplacedByTheNameOfItsTypeKeepsTheOthers() {
        try (ApplicationContext context = run(Map.of(
            "each-replacement", "type-name",
            "replaced-context.sources.source.url", "x",
            "replaced-context.sources.two.url", "x"))) {
            assertEquals(List.of("original-two"), CREATED);
            assertEquals("original-two", context.getBean(Source.class, Qualifiers.byName("two")).name());
        }
    }

    @Test
    void contextBeanReplacedThroughComposedAnnotationIsNotCreated() {
        try (ApplicationContext context = run(Map.of("replacement", "composed"))) {
            assertEquals(List.of("composed"), CREATED);
            assertEquals("composed", context.getBean(Service.class).name());
        }
    }

    @Test
    void contextBeanOfUnrelatedTypeWithTheReplacedNameIsCreated() {
        try (ApplicationContext context = run(Map.of("unrelated", "true"))) {
            assertEquals(List.of("unrelated"), CREATED);
        }
    }

    @Test
    void contextBeanOfUnrelatedTypeWithTheNameReplacedAtRuntimeIsCreated() {
        try (ApplicationContext context = ApplicationContext.builder(Map.of(
            "spec.name", "ReplacedContextBeanTest", "unrelated", "runtime")).build()) {
            context.registerBeanDefinition(RuntimeBeanDefinition.builder(Service.class, () -> () -> "runtime")
                .named("shared")
                .singleton(true)
                .replaces(OriginalService.class)
                .build());
            context.start();
            assertEquals(List.of("unrelated"), CREATED);
        }
    }

    @Test
    void parallelBeanReplacedBySingletonIsNotCreated() throws InterruptedException {
        try (ApplicationContext context = run(Map.of("parallel", "true"))) {
            // the parallel beans are being created, closing the context awaits those in flight
            assertTrue(context.getBean(ParallelLatch.class).latch.await(10, TimeUnit.SECONDS));
            assertEquals("parallel-replacement", context.getBean(ParallelService.class).name());
        }
        assertEquals(List.of("parallel-replacement"), CREATED);
    }

    private static ApplicationContext run(Map<String, Object> properties) {
        Map<String, Object> all = new HashMap<>(properties);
        all.put("spec.name", "ReplacedContextBeanTest");
        return ApplicationContext.run(all);
    }

    interface Service {
        String name();
    }

    abstract static class RecordedService implements Service {
        private final String name;

        RecordedService(String name) {
            this.name = name;
            CREATED.add(name);
        }

        @Override
        public String name() {
            return name;
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(missingProperty = "each-replacement")
    @Requires(missingProperty = "parallel")
    @Requires(missingProperty = "unrelated")
    @Context
    static class OriginalService extends RecordedService {
        OriginalService() {
            super("original");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "replacement", value = "singleton")
    @Replaces(OriginalService.class)
    @Singleton
    static class SingletonService extends RecordedService {
        SingletonService() {
            super("singleton");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "replacement", value = "prototype")
    @Replaces(OriginalService.class)
    @Prototype
    static class PrototypeService extends RecordedService {
        PrototypeService() {
            super("prototype");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "replacement", value = "context")
    @Replaces(OriginalService.class)
    @Context
    static class ContextService extends RecordedService {
        ContextService() {
            super("context");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @EachProperty(value = "replaced-context.sources", primary = "default")
    record SourceConfiguration(@Parameter String name, String url) {
    }

    record Source(String name) {
        Source {
            CREATED.add(name);
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Factory
    static class SourceFactory {
        @Context
        @EachBean(SourceConfiguration.class)
        Source source(SourceConfiguration configuration) {
            return new Source("original-" + configuration.name());
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "each-replacement", value = "all")
    @Factory
    static class ReplacementSourceFactory {
        @Replaces(value = Source.class, factory = SourceFactory.class)
        @Singleton
        @EachBean(SourceConfiguration.class)
        Source source(SourceConfiguration configuration) {
            return new Source("replacement-" + configuration.name());
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "each-replacement", value = "named")
    @Factory
    static class NamedReplacementSourceFactory {
        @Replaces(value = Source.class, named = "one")
        @Singleton
        @Named("one")
        Source source() {
            return new Source("replacement-one");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "each-replacement", value = "type-name")
    @Factory
    static class TypeNameReplacementSourceFactory {
        @Replaces(value = Source.class, named = "source")
        @Singleton
        @Named("source")
        Source source() {
            return new Source("replacement-source");
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Replaces(OriginalService.class)
    @interface ReplacesOriginalService {
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "replacement", value = "composed")
    @ReplacesOriginalService
    @Context
    static class ComposedService extends RecordedService {
        ComposedService() {
            super("composed");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "unrelated")
    @Context
    @Named("shared")
    static class Unrelated {
        Unrelated() {
            CREATED.add("unrelated");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "unrelated", value = "true")
    @Replaces(named = "shared")
    @Singleton
    static class NameOnlyReplacement {
        NameOnlyReplacement() {
            CREATED.add("name-only");
        }
    }

    interface SourceConsumer {
        Source source();
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "consumer", value = "early")
    @Context
    @Order(-1000)
    record EarlyConsumer(Source source) implements SourceConsumer {
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "consumer", value = "late")
    @Context
    @Order(1000)
    record LateConsumer(Source source) implements SourceConsumer {
    }

    interface ParallelService extends Service {
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "parallel")
    @Singleton
    @Parallel
    static class OriginalParallelService extends RecordedService implements ParallelService {
        OriginalParallelService() {
            super("parallel-original");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "parallel")
    @Replaces(OriginalParallelService.class)
    @Singleton
    static class ReplacementParallelService extends RecordedService implements ParallelService {
        ReplacementParallelService() {
            super("parallel-replacement");
        }
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "parallel")
    @Singleton
    static class ParallelLatch {
        final CountDownLatch latch = new CountDownLatch(1);
    }

    @Requires(property = "spec.name", value = "ReplacedContextBeanTest")
    @Requires(property = "parallel")
    @Singleton
    @Parallel
    static class ParallelProbe {
        ParallelProbe(ParallelLatch latch) {
            latch.latch.countDown();
        }
    }
}
