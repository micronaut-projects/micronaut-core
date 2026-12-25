package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.python.PythonContextRuntime.PythonClassReference;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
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
