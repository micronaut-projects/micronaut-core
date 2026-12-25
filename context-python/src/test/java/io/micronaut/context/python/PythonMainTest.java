package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.python.PythonContextRuntime.PythonClassReference;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How long the context of a Python main method lives, and when generated code resolves it.
 */
final class PythonMainTest {

    private static final PythonClassReference MAIN = new PythonClassReference("main_method", "Main", new String[0], "Main", "class:main_method.Main");

    private final AtomicReference<Context> mainContext = new AtomicReference<>();
    private final AtomicReference<ApplicationContext> application = new AtomicReference<>();

    @Test
    void theContextClosesWithTheMethod() {
        main(this::recordContext);

        assertFalse(PythonContextRuntime.isInitialized());
        assertClosed(mainContext.get());
    }

    @Test
    void theContextStaysUntilTheApplicationHasClosed() {
        main(() -> {
            recordContext();
            application.set(run());
        });

        assertNotEquals(mainContext.get(), PythonContextRuntime.getContext(), "generated code resolves the application's context");
        assertEquals(3, mainContext.get().eval(PYTHON, "1 + 2").asInt());
        assertTrue(PythonApplicationRuntime.isInstalled(mainContext.get()), "the application may hold an object of the main method");

        application.get().close();

        assertFalse(PythonContextRuntime.isInitialized(), "the main method has ended: it is no application");
        assertClosed(mainContext.get());
    }

    @Test
    void aFailedMethodIsNoApplicationAndItsExceptionCanBeRead() {
        PolyglotException failure = assertThrows(PolyglotException.class, () -> invoke("fail", () -> { }));

        assertFalse(PythonContextRuntime.isInitialized());
        assertEquals("ValueError: the main method failed", failure.getMessage());
        assertTrue(failure.getGuestObject().hasMember("args"));

        main(this::recordContext);

        assertThrows(RuntimeException.class, () -> failure.getGuestObject().getMember("args"), "the next main method replaces the context");
        assertClosed(mainContext.get());
    }

    @Test
    void theContextClosesAlsoAfterAReset() {
        main(() -> {
            recordContext();
            application.set(run());
        });
        Context first = mainContext.get();
        PythonContextRuntime.resetContext();
        application.get().close();

        main(this::recordContext);

        assertNotEquals(first, mainContext.get());
        assertClosed(first);
        assertClosed(mainContext.get());
    }

    @Test
    void theExceptionCanBeReadAfterAnApplicationHasClosed() {
        PolyglotException failure = assertThrows(PolyglotException.class, () -> invoke("run_and_fail", () -> application.set(run())));

        application.get().close();
        run().close();

        assertTrue(failure.getGuestObject().hasMember("args"));
        PythonContextRuntime.resetContext();
    }

    @Test
    void theApplicationHasAContextOfItsOwnAlsoWhenContextsAreReused() {
        PythonContextRuntime.setReuseContext(true);
        try {
            main(() -> {
                recordContext();
                application.set(run());
            });

            assertNotEquals(mainContext.get(), PythonContextRuntime.getContext());
            assertEquals(3, PythonContextRuntime.getContext().eval(PYTHON, "1 + 2").asInt());
        } finally {
            PythonContextRuntime.setReuseContext(false);
            application.get().close();
            PythonContextRuntime.resetContext();
        }
        assertClosed(mainContext.get());
    }

    @Test
    void aResetClosesTheContextOfAFailedMethod() {
        PolyglotException failure = assertThrows(PolyglotException.class, () -> invoke("fail", () -> { }));
        assertTrue(failure.getGuestObject().hasMember("args"));

        PythonContextRuntime.resetContext();

        assertThrows(RuntimeException.class, () -> failure.getGuestObject().getMember("args"));
    }

    @Test
    void aResetClosesTheContextOfAFailedMethodAlsoWhenContextsAreReused() {
        PythonContextRuntime.setReuseContext(true);
        try {
            PolyglotException failure = assertThrows(PolyglotException.class, () -> invoke("fail", () -> { }));

            PythonContextRuntime.resetContext();

            assertThrows(RuntimeException.class, () -> failure.getGuestObject().getMember("args"));
        } finally {
            PythonContextRuntime.setReuseContext(false);
        }
    }

    @Test
    void aMethodOfAnotherClassLoaderDoesNotRunInTheContext() {
        Class<?> child = Proxy.newProxyInstance(new ClassLoader(getClass().getClassLoader()) { }, new Class<?>[] {Runnable.class},
            (proxy, method, arguments) -> null).getClass();
        AtomicBoolean ran = new AtomicBoolean();

        main(() -> assertThrows(IllegalStateException.class,
            () -> PythonMain.invoke(child, MAIN, "main", List.of((Runnable) () -> ran.set(true)))));
        assertFalse(ran.get());

        // the child may have a module of its own in place of one of its parent
        PythonMain.invoke(child, MAIN, "main", List.of((Runnable) () ->
            assertThrows(IllegalStateException.class, () -> main(() -> ran.set(true)))));
        assertFalse(ran.get());

        main(() -> ran.set(true));
        assertTrue(ran.get());
    }

    @Test
    void methodsThatRunAtTheSameTimeShareAContextUntilTheLastEnds() throws Exception {
        CountDownLatch firstRuns = new CountDownLatch(1);
        CountDownLatch secondRuns = new CountDownLatch(1);
        CountDownLatch firstEnded = new CountDownLatch(1);
        AtomicReference<Context> secondContext = new AtomicReference<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<?> first = threads.submit(() -> main(() -> {
                recordContext();
                firstRuns.countDown();
                await(secondRuns);
            }));
            await(firstRuns);
            Future<?> second = threads.submit(() -> main(() -> {
                secondRuns.countDown();
                await(firstEnded);
                secondContext.set(PythonContextRuntime.getContext());
            }));
            first.get(1, TimeUnit.MINUTES);
            firstEnded.countDown();
            second.get(1, TimeUnit.MINUTES);
        }

        assertEquals(mainContext.get(), secondContext.get());
        assertFalse(PythonContextRuntime.isInitialized());
        assertClosed(mainContext.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(1, TimeUnit.MINUTES));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private void recordContext() {
        mainContext.set(PythonContextRuntime.getContext());
    }

    private static ApplicationContext run() {
        return ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false));
    }

    private static void main(Runnable body) {
        invoke("main", body);
    }

    private static void invoke(String method, Runnable body) {
        PythonMain.invoke(PythonMainTest.class, MAIN, method, List.of(body));
    }

    private static void assertClosed(Context context) {
        assertThrows(RuntimeException.class, () -> context.eval(PYTHON, "1 + 2"));
    }
}
