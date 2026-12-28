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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    private static final PythonContextRuntime.PythonClassReference FIRST = mutual("First");
    private static final PythonContextRuntime.PythonClassReference SECOND = mutual("Second");
    private static final PythonContextRuntime.PythonClassReference FAILING = new PythonContextRuntime.PythonClassReference(
        "example.failing",
        "Failing",
        new String[0],
        "Failing",
        "class-instance:example.failing.Failing"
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
        PythonApplicationRuntime runtime = null;
        try {
            Value earlier;
            try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
                primary = applicationContext.getBean(Context.class, Qualifiers.byName(PYTHON));
                runtime = applicationContext.getBean(PythonApplicationRuntime.class);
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
            closeReused(runtime, primary);
        }
    }

    @Test
    void anApplicationEndingWhileAConstructorRunsGivesTheNextOneAnInstanceOfItsOwn() throws Exception {
        writeModule();
        PythonContextRuntime.setReuseContext(true);
        Context primary = null;
        PythonApplicationRuntime runtime = null;
        Semaphore entered = new Semaphore(0);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Value> earlier = new AtomicReference<>();
        AtomicReference<Value> later = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread first = null;
        Thread second = null;
        try {
            Value module;
            try (ApplicationContext applicationContext = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
                primary = applicationContext.getBean(Context.class, Qualifiers.byName(PYTHON));
                runtime = applicationContext.getBean(PythonApplicationRuntime.class);
                module = importModule(primary);
                module.putMember("entered", entered);
                module.putMember("release", release);
                first = daemon(resolver(primary, COUNTED, earlier, failure));
                assertTrue(entered.tryAcquire(30, TimeUnit.SECONDS), "the first application's constructor did not start");
            }
            // the first application ended while its constructor still runs
            try (ApplicationContext ignored = ApplicationContext.run(Map.of("micronaut.python.pool.enabled", false))) {
                second = daemon(resolver(primary, COUNTED, later, failure));
                assertTrue(entered.tryAcquire(30, TimeUnit.SECONDS),
                    "the next application must construct its own instance, not wait for the construction of the one before");
                release.countDown();
                first.join(TimeUnit.SECONDS.toMillis(30));
                second.join(TimeUnit.SECONDS.toMillis(30));
                assertFalse(first.isAlive() || second.isAlive(), "a caller did not finish");
                assertNull(failure.get());

                assertNotEquals(earlier.get(), later.get(), "the next application must not get the instance of the one before");
                Context shared = primary;
                Value again = PythonContextRuntime.withPrimaryContext(context -> PythonContextRuntime.pooledClassInstance(COUNTED, shared));
                assertTrue(later.get().equals(again), "the instance the old constructor completed must not replace the next application's");
                assertEquals(2, module.getMember("constructed").getArraySize());
            }
        } finally {
            release.countDown();
            join(first);
            join(second);
            closeReused(runtime, primary);
        }
    }

    @Test
    void constructorsThatNeedEachOtherOnTwoThreadsFailInsteadOfWaitingForever() throws Exception {
        writeModule();
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value module = importModule(context, "example.mutual");
            // both constructors start before either asks for the other
            CyclicBarrier bothConstructing = new CyclicBarrier(2);
            Runnable barrier = () -> {
                try {
                    bothConstructing.await(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            Function<String, Value> resolve = name -> PythonContextRuntime.pooledClassInstance(mutual(name), context);
            module.putMember("barrier", barrier);
            module.putMember("resolve", resolve);
            List<Throwable> failures = new ArrayList<>();
            AtomicReference<Throwable> firstFailure = new AtomicReference<>();
            AtomicReference<Throwable> secondFailure = new AtomicReference<>();

            Thread first = daemon(resolver(context, FIRST, new AtomicReference<>(), firstFailure));
            Thread second = daemon(resolver(context, SECOND, new AtomicReference<>(), secondFailure));
            first.join(TimeUnit.SECONDS.toMillis(30));
            second.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(first.isAlive() || second.isAlive(), "the constructors wait for each other forever");
            assertNotNull(firstFailure.get(), "the first construction cannot complete");
            assertNotNull(secondFailure.get(), "the second construction cannot complete");
            failures.add(firstFailure.get());
            failures.add(secondFailure.get());
            assertTrue(failures.stream().anyMatch(PythonPooledClassInstanceTest::reportsTheCycle),
                "a failure must name the constructors that need each other: " + failures);
            assertEquals(0, module.getMember("constructed").getArraySize());
        }
    }

    @Test
    void aCallerWaitingForAConstructionThatFailsGetsTheSameFailure() throws Exception {
        writeModule();
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            Value module = importModule(context, "example.failing");
            Semaphore entered = new Semaphore(0);
            CountDownLatch release = new CountDownLatch(1);
            module.putMember("entered", entered);
            module.putMember("release", release);
            // the Error reaches Java wrapped as a polyglot exception: anErrorOfTheConstruction... throws one unwrapped
            module.putMember("failure", (Runnable) () -> {
                throw new AssertionError("the constructor failed");
            });
            AtomicReference<Throwable> constructorFailure = new AtomicReference<>();
            AtomicReference<Throwable> waiterFailure = new AtomicReference<>();

            Thread constructor = daemon(resolver(context, FAILING, new AtomicReference<>(), constructorFailure));
            assertTrue(entered.tryAcquire(30, TimeUnit.SECONDS), "the constructor did not start");
            Thread waiter = daemon(resolver(context, FAILING, new AtomicReference<>(), waiterFailure));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (waiter.getState() != Thread.State.WAITING && waiter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            release.countDown();
            constructor.join(TimeUnit.SECONDS.toMillis(30));
            waiter.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(constructor.isAlive() || waiter.isAlive(), "a caller did not finish");
            assertTrue(reports(constructorFailure.get(), "the constructor failed"), "constructor: " + constructorFailure.get());
            assertTrue(reports(waiterFailure.get(), "the constructor failed"),
                "the waiting caller must get the constructor's failure: " + waiterFailure.get());
            assertEquals(1, module.getMember("constructed").getArraySize(), "the waiter must not construct again");
        }
    }

    @Test
    void anErrorOfTheConstructionReachesTheConstructorAndTheWaiterUnchanged() throws Exception {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            // thrown by the Java construction itself, not wrapped as a polyglot exception
            AssertionError error = new AssertionError("the construction failed");
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger constructions = new AtomicInteger();
            Supplier<Value> construction = () -> {
                constructions.incrementAndGet();
                started.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw error;
            };
            AtomicReference<Throwable> constructorFailure = new AtomicReference<>();
            AtomicReference<Throwable> waiterFailure = new AtomicReference<>();

            Thread constructor = daemon(constructing(context, construction, constructorFailure));
            assertTrue(started.await(30, TimeUnit.SECONDS), "the construction did not start");
            Thread waiter = daemon(constructing(context, construction, waiterFailure));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (waiter.getState() != Thread.State.WAITING && waiter.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            release.countDown();
            constructor.join(TimeUnit.SECONDS.toMillis(30));
            waiter.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(constructor.isAlive() || waiter.isAlive(), "a caller did not finish");
            assertSame(error, constructorFailure.get(), "the constructor must get its own Error");
            assertSame(error, waiterFailure.get(), "the waiting caller must get the constructor's Error");
            assertEquals(1, constructions.get(), "the waiter must not construct again");
        }
    }

    @Test
    void aCallerTryingAgainAsSoonAsTheConstructionFailedConstructsAgain() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            IllegalStateException failure = new IllegalStateException("the first construction failed");
            Value second = context.asValue("second");
            AtomicInteger constructions = new AtomicInteger();
            AtomicReference<Object> retried = new AtomicReference<>();
            String key = PythonContextRuntime.classCacheKey(FAILING);
            Supplier<Value> construction = () -> {
                constructions.incrementAndGet();
                // runs as the failure completes the construction, where a woken waiter would try again
                PythonContextRegistry.state(context).pooledInstances.get(key).instance.whenComplete((value, ignored) -> {
                    try {
                        retried.set(PythonContextRuntime.pooledClassInstance(FAILING, context, () -> {
                            constructions.incrementAndGet();
                            return second;
                        }));
                    } catch (Throwable e) {
                        retried.set(e);
                    }
                });
                throw failure;
            };

            assertSame(failure, assertThrows(IllegalStateException.class,
                () -> PythonContextRuntime.pooledClassInstance(FAILING, context, construction)));
            assertSame(second, retried.get(), "trying again must construct again, not get the failure");
            assertEquals(2, constructions.get());
        }
    }

    private static Runnable constructing(Context context, Supplier<Value> construction, AtomicReference<Throwable> failure) {
        return () -> {
            try {
                PythonContextRuntime.pooledClassInstance(FAILING, context, construction);
            } catch (Throwable e) {
                failure.set(e);
            }
        };
    }

    private static boolean reports(Throwable failure, String text) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.contains(text)) {
                return true;
            }
        }
        return false;
    }

    private static boolean reportsTheCycle(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && message.contains("need instances of each other")) {
                return true;
            }
        }
        return false;
    }

    private static PythonContextRuntime.PythonClassReference mutual(String name) {
        return new PythonContextRuntime.PythonClassReference("example.mutual", name, new String[0], name, "class-instance:example.mutual." + name);
    }

    private static Runnable resolver(Context context, PythonContextRuntime.PythonClassReference classReference,
                                     AtomicReference<Value> result, AtomicReference<Throwable> failure) {
        return () -> {
            try {
                result.set(PythonContextRegistry.withExecutionFrame(context, () -> PythonContextRuntime.pooledClassInstance(classReference, context)));
            } catch (Throwable e) {
                failure.set(e);
            }
        };
    }

    private static Thread daemon(Runnable runnable) {
        Thread thread = new Thread(runnable);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void join(Thread thread) throws InterruptedException {
        if (thread != null) {
            thread.join(TimeUnit.SECONDS.toMillis(30));
        }
    }

    /**
     * Ends the reuse this fixture turned on: uninstalls the runtime its first application installed, which a
     * reused context keeps installed, so a later test cannot resolve it, and closes the context.
     */
    private static void closeReused(PythonApplicationRuntime runtime, Context primary) {
        PythonContextRuntime.setReuseContext(false);
        if (runtime != null) {
            PythonApplicationRuntime.uninstall(runtime);
        }
        if (primary != null) {
            GraalPyContextFactory.closeContext(primary);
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
        return importModule(context, "example.counted");
    }

    private Value importModule(Context context, String moduleName) {
        context.getBindings(PYTHON).putMember("root", root.toString());
        context.eval(PYTHON, "import sys\nif root not in sys.path: sys.path.insert(0, root)");
        context.getBindings(PYTHON).putMember("module_name", moduleName);
        return context.eval(PYTHON, "import importlib\nimportlib.import_module(module_name)");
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
        Path failingPath = root.resolve("example").resolve("failing");
        Files.createDirectories(failingPath);
        Files.writeString(failingPath.resolve("__init__.py"), """
            constructed = []
            entered = None
            release = None
            failure = None

            class Failing:
                def __init__(self):
                    constructed.append(1)
                    entered.release()
                    getattr(release, "await")()
                    failure.run()
            """);
        Path mutualPath = root.resolve("example").resolve("mutual");
        Files.createDirectories(mutualPath);
        Files.writeString(mutualPath.resolve("__init__.py"), """
            constructed = []
            barrier = None
            resolve = None

            class First:
                def __init__(self):
                    barrier.run()
                    self.other = resolve.apply("Second")
                    constructed.append(self)

            class Second:
                def __init__(self):
                    barrier.run()
                    self.other = resolve.apply("First")
                    constructed.append(self)
            """);
    }
}
