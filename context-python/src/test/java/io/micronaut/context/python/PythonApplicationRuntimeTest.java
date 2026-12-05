package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The application runtime owns the primary context, the pool and the offload executor of one
 * application; generated code resolves the runtime installed last, and a nested application that
 * closes hands the enclosing one back.
 */
final class PythonApplicationRuntimeTest {

    @Test
    void theRuntimeBeanIsBoundToThePrimaryContextAndThePoolRegistersThere() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonApplicationRuntime runtime = applicationContext.getBean(PythonApplicationRuntime.class);
            assertSame(runtime, PythonApplicationRuntime.current());
            assertTrue(runtime.owns(applicationContext.getBean(Context.class)));
            assertSame(applicationContext.getBean(PythonPool.class), runtime.pool());
            assertNotNull(runtime.pooledExecutorServiceProvider());
            assertSame(runtime.context(), PythonContextRuntime.getContext());
        }
        assertNull(PythonApplicationRuntime.current(), "closing the application uninstalls its runtime");
        assertFalse(PythonContextRuntime.isInitialized());
    }

    @Test
    void aDisabledPoolLeavesTheRuntimeWithoutPool() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
            PythonApplicationRuntime runtime = applicationContext.getBean(PythonApplicationRuntime.class);
            assertNull(runtime.pool());
            assertSame(applicationContext.getBean(PythonPool.class), applicationContext.getBean(PythonPool.class));
        }
    }

    @Test
    void installedRuntimesNestAndUninstallingTheInnerOneRestoresTheOuterOne() {
        try (Context first = Context.newBuilder(PYTHON).allowAllAccess(true).build();
             Context second = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonApplicationRuntime outer = PythonContextRuntime.setContext(first, null);
            assertTrue(PythonContextRuntime.isCurrentContext(first));
            assertTrue(PythonContextRuntime.isCurrentContext(first.eval(PYTHON, "object()").getContext()), "a context view matches the primary context");

            PythonApplicationRuntime inner = PythonContextRuntime.setContext(second, null);
            assertSame(inner, PythonApplicationRuntime.current());
            assertTrue(PythonContextRuntime.isCurrentContext(second));
            assertFalse(PythonContextRuntime.isCurrentContext(first));

            assertTrue(PythonApplicationRuntime.uninstall(inner), "the inner runtime was installed");
            assertSame(outer, PythonApplicationRuntime.current(), "the outer runtime is resolved again");
            assertTrue(PythonContextRuntime.isCurrentContext(first));
            assertFalse(PythonApplicationRuntime.uninstall(inner), "an uninstalled runtime is not installed");

            PythonApplicationRuntime replacement = PythonContextRuntime.setContext(second, null);
            assertTrue(PythonApplicationRuntime.uninstall(outer), "an enclosing runtime can be uninstalled while a nested one is installed");
            assertSame(replacement, PythonApplicationRuntime.current(), "uninstalling the enclosing runtime leaves the nested one in place");

            PythonContextRuntime.resetContext();
            assertNull(PythonApplicationRuntime.current());
            assertFalse(PythonContextRuntime.isCurrentContext(second));
            assertTrue(PythonContextRuntime.isCurrentContext(null));
        } finally {
            PythonContextRuntime.resetContext();
        }
    }

    @Test
    void resetContextUninstallsEveryRuntime() {
        try (Context first = Context.newBuilder(PYTHON).allowAllAccess(true).build();
             Context second = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonContextRuntime.setContext(first, null);
            PythonContextRuntime.setContext(second, null);

            PythonContextRuntime.resetContext();

            assertNull(PythonApplicationRuntime.current());
            assertFalse(PythonContextRuntime.isInitialized());
        } finally {
            PythonContextRuntime.resetContext();
        }
    }

    @Test
    void aNestedApplicationOwnsItsOwnContextAndRestoresTheEnclosingRuntimeWhenItCloses() {
        try (ApplicationContext outer = ApplicationContext.run()) {
            PythonApplicationRuntime outerRuntime = outer.getBean(PythonApplicationRuntime.class);
            Context outerContext = outer.getBean(Context.class, Qualifiers.byName(PYTHON));
            Context nestedContext;
            try (ApplicationContext nested = ApplicationContext.run()) {
                PythonApplicationRuntime nestedRuntime = nested.getBean(PythonApplicationRuntime.class);
                nestedContext = nested.getBean(Context.class, Qualifiers.byName(PYTHON));
                assertNotSame(outerRuntime, nestedRuntime);
                assertNotSame(outerContext, nestedContext, "a nested application builds its own primary context");
                assertSame(nestedRuntime, PythonApplicationRuntime.current(), "generated code resolves the nested application while it runs");
                assertSame(nestedContext, PythonContextRuntime.getContext());
            }
            assertSame(outerRuntime, PythonApplicationRuntime.current(), "closing the nested application restores the enclosing runtime");
            assertSame(outerContext, PythonContextRuntime.getContext());
            assertEquals(3, outerContext.eval(PYTHON, "1 + 2").asInt(), "the enclosing context is still open");
            assertClosed(nestedContext, "the nested context is closed");
        }
        assertNull(PythonApplicationRuntime.current());
        assertFalse(PythonContextRuntime.isInitialized());
    }

    @Test
    void aNestedApplicationClosedInsideAnExecutionOfTheEnclosingContextIsClosedOnceThatExecutionEnds() {
        try (ApplicationContext outer = ApplicationContext.run()) {
            PythonApplicationRuntime outerRuntime = outer.getBean(PythonApplicationRuntime.class);
            Context outerContext = outer.getBean(Context.class, Qualifiers.byName(PYTHON));
            // a Python test method of the enclosing application runs ApplicationContext.run(...) and closes it
            Context nestedContext = PythonContextRegistry.withExecutionFrame(outerContext, () -> {
                ApplicationContext nested = ApplicationContext.run();
                Context context = nested.getBean(Context.class, Qualifiers.byName(PYTHON));
                nested.close();
                assertSame(outerRuntime, PythonApplicationRuntime.current(), "the enclosing runtime is resolved as soon as the nested application closes");
                assertEquals(3, context.eval(PYTHON, "1 + 2").asInt(), "the nested context stays open until the enclosing execution ends");
                return context;
            });
            assertClosed(nestedContext, "the nested context is closed after the execution");
            assertSame(outerRuntime, PythonApplicationRuntime.current());
            assertEquals(3, outerContext.eval(PYTHON, "1 + 2").asInt(), "the enclosing context is still open");
        }
        assertNull(PythonApplicationRuntime.current());
    }

    @Test
    void aNestedApplicationThatClosesLeavesTheAsyncioSettingsOfTheEnclosingOne() {
        PythonEventLoop outerLoop = new IdleEventLoop();
        try (ApplicationContext outer = ApplicationContext.run()) {
            // the settings in effect are the enclosing application's: the loop provider joins them
            PythonAsyncioRuntime.setEventLoopProviders(List.of(() -> Optional.of(outerLoop)));
            assertSame(outerLoop, PythonAsyncioRuntime.currentEventLoopForContext());
            assertNotNull(PythonAsyncioRuntime.ExecutorAdapter.blockingExecutor());

            try (ApplicationContext nested = ApplicationContext.run(Map.of("micronaut.python.asyncio.enabled", false))) {
                assertNotNull(nested.getBean(PythonApplicationRuntime.class));
                assertNull(PythonAsyncioRuntime.currentEventLoopForContext(), "the nested application has its own settings while it runs");
            }

            assertSame(outerLoop, PythonAsyncioRuntime.currentEventLoopForContext(), "the enclosing application keeps its event loops");
            assertNotNull(PythonAsyncioRuntime.ExecutorAdapter.blockingExecutor(), "the enclosing application keeps its blocking executor");
            Value none = outer.getBean(Context.class, Qualifiers.byName(PYTHON)).eval(PYTHON, "None");
            assertDoesNotThrow(() -> PythonAsyncioRuntime.toCompletionStage(none), "asyncio stays enabled for the enclosing application");
        } finally {
            PythonAsyncioRuntime.setEventLoopProviders(List.of());
        }
        assertNull(PythonAsyncioRuntime.currentEventLoopForContext());
        assertNull(PythonAsyncioRuntime.ExecutorAdapter.blockingExecutor(), "no application, no blocking executor");
    }

    @Test
    void anEnclosingApplicationThatClosesFirstLeavesTheAsyncioSettingsOfTheNestedOne() {
        ApplicationContext outer = ApplicationContext.run();
        try (ApplicationContext nested = ApplicationContext.run()) {
            outer.close();
            assertNotNull(PythonAsyncioRuntime.ExecutorAdapter.blockingExecutor(), "the nested application keeps its blocking executor");
        } finally {
            if (outer.isRunning()) {
                outer.close();
            }
        }
        assertNull(PythonAsyncioRuntime.ExecutorAdapter.blockingExecutor());
    }

    /**
     * A loop nothing runs on: only its identity matters.
     */
    private static final class IdleEventLoop implements PythonEventLoop {
        @Override
        public boolean inEventLoop() {
            return false;
        }

        @Override
        public void execute(Runnable runnable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable runnable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public double time() {
            return 0;
        }
    }

    /**
     * A context closed with cancellation reports its closure as a cancelled polyglot exception; one
     * closed without does as an illegal state.
     */
    private static void assertClosed(Context context, String message) {
        RuntimeException e = assertThrows(RuntimeException.class, () -> context.eval(PYTHON, "1"), message);
        assertTrue(e instanceof IllegalStateException || (e instanceof PolyglotException polyglotException && polyglotException.isCancelled()), message + ": " + e);
    }
}
