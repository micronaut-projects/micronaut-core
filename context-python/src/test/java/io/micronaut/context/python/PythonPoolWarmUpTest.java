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
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.python.annotation.PythonClass;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pre-started pooled context imports the Python classes of the application's beans before its first borrow, so
 * that the first request it serves does not pay for importing the application.
 */
final class PythonPoolWarmUpTest {

    private static final String PRESTART = PythonPoolConfiguration.PREFIX + ".prestart";
    private static final String SIZE = PythonPoolConfiguration.PREFIX + ".size";
    private static final String NATIVE_ACCESS = GraalPyContextConfiguration.PREFIX + ".allow-native-access";
    private static final String CONTEXT_ISOLATE = GraalPyContextConfiguration.PREFIX + ".options." + PythonPool.ISOLATE_NATIVE_MODULES_OPTION;
    private static final PythonContextRuntime.PythonClassReference GREETER = PythonContextRuntime.pythonClassReference(GreeterBean.class);
    private static final PythonContextRuntime.PythonClassReference BROKEN = PythonContextRuntime.pythonClassReference(BrokenBean.class);

    @Test
    void prestartedContextImportsTheApplicationClassesBeforeItsFirstBorrow() throws Exception {
        try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1))) {
            PythonPool pool = awaitPrestart(context);
            assertEquals(1, pool.availableContextCount());
            assertEquals(0, pool.statistics().activeContexts(), "the context is idle once its classes are imported");

            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertTrue(isImported(borrowed, "WarmUpGreeter"), "the module of the bean's class is imported before the first borrow");
                    // resolved as a first use resolves it: the class is cached in the context
                    assertTrue(PythonContextRegistry.state(borrowed).classes.containsKey(PythonContextRuntime.classCacheKey(GREETER)));
                    // only imported: no instance is created and no method runs
                    assertEquals(0, borrowed.eval(PYTHON, "__import__('WarmUpGreeter').WarmUpGreeter.created").asInt());
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
            // the primary context is left alone
            Context primary = context.getBean(PythonApplicationRuntime.class).context();
            assertFalse(PythonContextRegistry.withExecutionFrame(primary, () -> isImported(primary, "WarmUpGreeter")));
            // the bridge call works on the warmed context, and creates the instance the first use creates
            assertEquals("Hello warm", pool.withClass(GREETER, greeter -> greeter.invokeMember("greet", "warm").asString()));
            assertEquals(1, pool.pooledContextCount(), "the call borrowed the pre-started context");
        }
    }

    @Test
    void aClassThatCannotBeImportedIsLeftToItsFirstUse() throws Exception {
        try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1))) {
            PythonPool pool = awaitPrestart(context);
            // the failure neither stops the pre-start nor the import of the classes after it
            assertEquals(1, pool.availableContextCount());
            assertEquals(1, pool.pooledContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    // the warm-up tried to import it once, and the import failed
                    assertEquals(1, brokenImportAttempts(borrowed));
                    assertFalse(isImported(borrowed, "WarmUpBroken"));
                    assertTrue(isImported(borrowed, "WarmUpGreeter"));
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
            // the first use imports it again, on the same context, and its caller gets the failure
            RuntimeException failure = assertThrows(RuntimeException.class,
                () -> pool.withClass(BROKEN, broken -> broken));
            assertTrue(messages(failure).contains("WarmUpBroken refuses to load"), messages(failure));
            assertEquals(1, pool.pooledContextCount());
            Context again = pool.borrow();
            try {
                assertEquals(2, (int) PythonContextRegistry.withLeasedExecutionFrame(again, () -> brokenImportAttempts(again)));
            } finally {
                pool.release(again);
            }
        }
    }

    @Test
    void noApplicationClassIsImportedWhenCExtensionsMayLoadInOneContextOnly() throws Exception {
        // without native module isolation, the context that imports a C extension first is the only one that can: a
        // warm-up importing the application's modules could take it from the context that would have loaded it
        try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1, NATIVE_ACCESS, true))) {
            PythonPool pool = awaitPrestart(context);
            assertEquals(1, pool.availableContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertFalse(isImported(borrowed, "WarmUpGreeter"));
                    // the runtime module is still imported ahead of the first borrow
                    assertNotNull(PythonContextRegistry.state(borrowed).runtimeModule.get());
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
        }
    }

    @Test
    void noApplicationClassIsImportedWhenNativeModuleIsolationIsTurnedOff() throws Exception {
        // set to false, isolation is a choice the pool does not warn about, but C extensions still load in one
        // context only
        try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1, NATIVE_ACCESS, true, CONTEXT_ISOLATE, "false"))) {
            PythonPool pool = awaitPrestart(context);
            assertEquals(1, pool.availableContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertFalse(isImported(borrowed, "WarmUpGreeter"));
                    assertFalse(isImported(borrowed, "WarmUpAttempts"));
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
        }
    }

    @Test
    void aPrestartedContextThatMayAccessNativeCodeImportsNoApplicationClass() throws Exception {
        // a customizer allows native access to the contexts built on other threads than the starting one: the primary
        // context has none, the pre-started one has it, and its warm-up could take C extensions from another context
        NativeAccessGraalPyContextCustomizer.allExcept = Thread.currentThread();
        try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1))) {
            PythonPool pool = awaitPrestart(context);
            Context primary = context.getBean(PythonApplicationRuntime.class).context();
            assertFalse(PythonContextRegistry.withExecutionFrame(primary, () -> mayAccessNativeCode(primary)));
            assertEquals(1, pool.availableContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertTrue(mayAccessNativeCode(borrowed));
                    assertFalse(isImported(borrowed, "WarmUpGreeter"));
                    assertFalse(isImported(borrowed, "WarmUpAttempts"));
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
        } finally {
            NativeAccessGraalPyContextCustomizer.allExcept = null;
        }
    }

    @Test
    void theClassOfABeanThatExposesOnlyAnotherTypeIsImported() throws Exception {
        // @Bean(typed = GreetingService.class): the bean is no candidate for ValueCoercible
        try (ApplicationContext context = ApplicationContext.builder()
                .properties(Map.of(SIZE, 2, PRESTART, 1))
                .beanDefinitions(RuntimeBeanDefinition.builder(ServiceGreeterBean.class, ServiceGreeterBean::new)
                    .exposedTypes(GreetingService.class)
                    .build())
                .start()) {
            PythonPool pool = awaitPrestart(context);
            assertTrue(context.containsBean(GreetingService.class));
            assertEquals(1, pool.availableContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertTrue(isImported(borrowed, "WarmUpGreeter"), "the module of the bean's class is imported before the first borrow");
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
        }
    }

    @Test
    void theClassOfABeanThatExposesOnlyAReplacedTypeIsNotImported() throws Exception {
        // the application's lookups of GreetingService find the replacement: the Python module never loads
        try (ApplicationContext context = ApplicationContext.builder()
                .properties(Map.of(SIZE, 2, PRESTART, 1))
                .beanDefinitions(
                    RuntimeBeanDefinition.builder(ServiceGreeterBean.class, ServiceGreeterBean::new)
                        .exposedTypes(GreetingService.class)
                        .build(),
                    RuntimeBeanDefinition.builder(GreetingService.class, JavaGreeter::new)
                        .replaces(ServiceGreeterBean.class)
                        .build())
                .start()) {
            PythonPool pool = awaitPrestart(context);
            assertTrue(context.getBean(GreetingService.class) instanceof JavaGreeter);
            assertEquals(1, pool.availableContextCount());
            Context borrowed = pool.borrow();
            try {
                PythonContextRegistry.withLeasedExecutionFrame(borrowed, () -> {
                    assertFalse(isImported(borrowed, "WarmUpGreeter"), "the module of a replaced bean's class is not imported");
                    return null;
                });
            } finally {
                pool.release(borrowed);
            }
        }
    }

    @Test
    void onlyIsolationSetToTrueWhereGraalPySupportsItLetsEveryContextLoadCExtensions() {
        assertTrue(PythonPool.isolatesNativeModules("true", "Linux"));
        assertTrue(PythonPool.isolatesNativeModules("TRUE", "Windows 11"));
        assertFalse(PythonPool.isolatesNativeModules("false", "Linux"));
        assertFalse(PythonPool.isolatesNativeModules("", "Linux"));
        // GraalPy cannot isolate native modules on macOS
        assertFalse(PythonPool.isolatesNativeModules("true", "Mac OS X"));
    }

    @Test
    void isolationIsNotVerifiedWhenAContextCustomizerMayChangeIt() {
        assertTrue(PythonPool.isolationIsVerified("true", "Linux", false));
        // a customizer runs after the configured options, and may set python.IsolateNativeModules to false
        assertFalse(PythonPool.isolationIsVerified("true", "Linux", true));
        assertFalse(PythonPool.isolationIsVerified(null, "Linux", false));
        assertFalse(PythonPool.isolationIsVerified("false", "Linux", false));
    }

    /**
     * The time of the first call on a pre-started context, which is not the primary one, and of the second call on
     * it. Run with {@code MICRONAUT_PYTHON_BENCHMARK=true}.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "MICRONAUT_PYTHON_BENCHMARK", matches = "true")
    void measureFirstCallOnAPrestartedContext() throws Exception {
        int runs = Integer.parseInt(System.getenv().getOrDefault("MICRONAUT_PYTHON_BENCHMARK_RUNS", "5"));
        List<String> rows = new ArrayList<>();
        for (int run = 1; run <= runs; run++) {
            long startup = System.nanoTime();
            try (ApplicationContext context = start(Map.of(SIZE, 2, PRESTART, 1))) {
                PythonPool pool = awaitPrestart(context);
                long prestartMillis = Duration.ofNanos(System.nanoTime() - startup).toMillis();
                long first = System.nanoTime();
                pool.withClass(GREETER, greeter -> greeter.invokeMember("greet", "first").asString());
                long firstMicros = (System.nanoTime() - first) / 1_000;
                long second = System.nanoTime();
                pool.withClass(GREETER, greeter -> greeter.invokeMember("greet", "second").asString());
                long secondMicros = (System.nanoTime() - second) / 1_000;
                assertEquals(1, pool.pooledContextCount(), "both calls ran on the pre-started context");
                String row = String.format("{\"run\": %d, \"startupAndPrestartMillis\": %d, \"firstCallMicros\": %d, \"secondCallMicros\": %d}",
                    run, prestartMillis, firstMicros, secondMicros);
                System.out.println("PYTHON_POOL_WARM_UP_BENCHMARK " + row);
                rows.add(row);
            }
        }
        assertEquals(runs, rows.size());
    }

    private static ApplicationContext start(Map<String, Object> properties) {
        return ApplicationContext.builder()
            .properties(properties)
            // listed first: its failure must not keep the greeter from being imported
            .beanDefinitions(
                RuntimeBeanDefinition.of(BrokenBean.class, BrokenBean::new),
                RuntimeBeanDefinition.of(GreeterBean.class, GreeterBean::new))
            .start();
    }

    private static PythonPool awaitPrestart(ApplicationContext context) throws InterruptedException {
        PythonPool pool = context.getBean(PythonPool.class);
        Thread prestart = pool.prestartThread();
        assertNotNull(prestart);
        prestart.join(Duration.ofSeconds(120));
        assertFalse(prestart.isAlive());
        return pool;
    }

    private static int brokenImportAttempts(Context context) {
        return context.eval(PYTHON, "__import__('WarmUpAttempts').broken").asInt();
    }

    private static String messages(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        return messages.toString();
    }

    private static boolean mayAccessNativeCode(Context context) {
        return context.eval(PYTHON, "__graalpython__.native_access_is_available()").asBoolean();
    }

    private static boolean isImported(Context context, String module) {
        return context.eval(PYTHON, "__import__('sys').modules.get('" + module + "') is not None").asBoolean();
    }

    /**
     * A bean generated from a Python class, as the compiler generates one; never created by the tests.
     */
    @PythonClass(packageName = PYTHON, rootName = "WarmUpGreeter", displayName = "WarmUpGreeter", cacheKey = "WarmUpGreeter")
    static final class GreeterBean implements ValueCoercible {
        @Override
        public Value asPolyglotValue() {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A service a bean generated from a Python class implements.
     */
    interface GreetingService {
    }

    /**
     * A bean generated from a Python class that exposes only its service, as {@code @Bean(typed = ...)} declares.
     */
    @PythonClass(packageName = PYTHON, rootName = "WarmUpGreeter", displayName = "WarmUpGreeter", cacheKey = "WarmUpGreeter")
    static final class ServiceGreeterBean implements ValueCoercible, GreetingService {
        @Override
        public Value asPolyglotValue() {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * A bean written in Java that replaces a bean generated from a Python class.
     */
    static final class JavaGreeter implements GreetingService {
    }

    /**
     * A bean generated from a Python class whose module fails to import.
     */
    @PythonClass(packageName = PYTHON, rootName = "WarmUpBroken", displayName = "WarmUpBroken", cacheKey = "WarmUpBroken")
    static final class BrokenBean implements ValueCoercible {
        @Override
        public Value asPolyglotValue() {
            throw new UnsupportedOperationException();
        }
    }
}
