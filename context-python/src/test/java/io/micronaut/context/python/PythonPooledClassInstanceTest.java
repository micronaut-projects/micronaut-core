package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The instance pooled calls use in a context the pool does not manage, such as the shared primary context.
 */
final class PythonPooledClassInstanceTest {

    private static final PythonContextRuntime.PythonClassReference COUNTED = new PythonContextRuntime.PythonClassReference(
        "example.counted",
        "Counted",
        new String[0],
        "Counted",
        "class-instance:example.counted.Counted"
    );

    @TempDir
    Path root;

    @Test
    void concurrentFirstUseOfTheSharedContextConstructsTheInstanceOnce() throws Exception {
        writeModule();
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value module = importModule(context);
            Semaphore entered = new Semaphore(0);
            CountDownLatch release = new CountDownLatch(1);
            module.putMember("entered", entered);
            module.putMember("release", release);
            AtomicReference<Value> first = new AtomicReference<>();
            AtomicReference<Value> second = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            Thread a = new Thread(() -> resolve(context, first, failure));
            a.start();
            assertTrue(entered.tryAcquire(30, TimeUnit.SECONDS), "the first caller did not reach __init__");
            Thread b = new Thread(() -> resolve(context, second, failure));
            b.start();
            // the second caller either waits for the first construction or, constructing again, for the
            // release in __init__: both wait, and only the second case runs __init__ again
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (b.getState() != Thread.State.WAITING && b.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            release.countDown();
            a.join(TimeUnit.SECONDS.toMillis(30));
            b.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(a.isAlive() || b.isAlive(), "a caller did not finish");
            assertNull(failure.get());
            assertEquals(1, module.getMember("constructed").getArraySize(), "__init__ ran more than once");
            assertTrue(first.get().equals(second.get()), "both callers must get the same instance");
        }
    }

    @Test
    void aReusedContextGivesTheNextApplicationInstancesOfItsOwn() throws Exception {
        writeModule();
        PythonContextRuntime.setReuseContext(true);
        Context primary = null;
        try {
            Value earlier;
            try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
                primary = applicationContext.getBean(Context.class, Qualifiers.byName(PYTHON));
                Value module = importModule(primary);
                module.putMember("entered", new Semaphore(0));
                module.putMember("release", new CountDownLatch(0));
                Context shared = primary;
                earlier = PythonContextRuntime.withPrimaryContext(context -> PythonContextRuntime.pooledClassInstance(COUNTED, shared));
                earlier.invokeMember("increment");
            }
            try (ApplicationContext ignored = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
                Context shared = primary;
                Value later = PythonContextRuntime.withPrimaryContext(context -> PythonContextRuntime.pooledClassInstance(COUNTED, shared));

                assertNotEquals(earlier, later, "the next application must not get the instance of the one before");
                assertEquals(1, later.invokeMember("increment").asInt());
            }
        } finally {
            PythonContextRuntime.setReuseContext(false);
            if (primary != null) {
                GraalPyContextFactory.closeContext(primary);
            }
        }
    }

    private static void resolve(Context context, AtomicReference<Value> result, AtomicReference<Throwable> failure) {
        try {
            result.set(PythonContextRegistry.withExecutionFrame(context, () -> PythonContextRuntime.pooledClassInstance(COUNTED, context)));
        } catch (Throwable e) {
            failure.set(e);
        }
    }

    private Value importModule(Context context) {
        context.getBindings(PYTHON).putMember("root", root.toString());
        context.eval(PYTHON, "import sys\nif root not in sys.path: sys.path.insert(0, root)");
        return context.eval(PYTHON, "import importlib\nimportlib.import_module('example.counted')");
    }

    private void writeModule() throws IOException {
        Path packagePath = root.resolve("example").resolve("counted");
        Files.createDirectories(packagePath);
        Files.writeString(root.resolve("example").resolve("__init__.py"), "");
        Files.writeString(packagePath.resolve("__init__.py"), """
            constructed = []
            entered = None
            release = None

            class Counted:
                def __init__(self):
                    constructed.append(1)
                    self.count = 0
                    entered.release()
                    getattr(release, "await")()

                def increment(self):
                    self.count += 1
                    return self.count
            """);
    }
}
