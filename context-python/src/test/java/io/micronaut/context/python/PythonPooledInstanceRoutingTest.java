package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanProvider;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which context the entry points of pooled beans with constructor arguments resolve an instance in.
 */
final class PythonPooledInstanceRoutingTest {

    @Test
    void anInstanceForACallerWithoutAContextComesFromThePrimaryContext() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            List<Context> producedIn = new CopyOnWriteArrayList<>();
            PythonPooledInstance holder = PythonPooledInstance.producedBy("Test", context -> {
                producedIn.add(context);
                return context.eval(PYTHON, "object()");
            });

            PythonPooledRuntime.findPooledInstance(holder);

            // a pooled context would be released before the instance is used, and the next
            // borrower would then share it with this caller
            assertEquals(1, producedIn.size());
            assertSame(PythonContextRuntime.getContext(), producedIn.get(0), "the instance must belong to the primary context");
            assertEquals(pool.pooledContextCount(), pool.availableContextCount(), "no context may stay leased");
        }
    }

    @Test
    void anAsyncCallFromAVirtualThreadRunsPythonOnAPlatformThread() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            applicationContext.getBean(PythonPool.class);
            PythonPooledInstance holder = PythonPooledInstance.producedBy("Test", context -> context.eval(PYTHON, """
                class Probe:
                    async def on_virtual_thread(self):
                        import java
                        return java.type("java.lang.Thread").currentThread().isVirtual()
                Probe()
                """));
            AtomicReference<Object> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    result.set(PythonPooledRuntime.invokePooledInstanceAsync(holder, "on_virtual_thread")
                        .toCompletableFuture()
                        .get(30, TimeUnit.SECONDS));
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            caller.join(TimeUnit.SECONDS.toMillis(60));

            assertNull(failure.get());
            // Python entered on a virtual thread pins its carrier; the other pooled entry points offload
            assertFalse((Boolean) result.get(), "the coroutine must not run on the virtual thread");
        }
    }

    @Test
    void anAsyncCallFromAVirtualThreadCompletesWhenTheIoExecutorIsVirtual() throws Exception {
        AtomicInteger virtualIoTasks = new AtomicInteger();
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ));
             ExecutorService virtualIo = Executors.newThreadPerTaskExecutor(runnable -> {
                 virtualIoTasks.incrementAndGet();
                 return Thread.ofVirtual().unstarted(runnable);
             })) {
            applicationContext.getBean(PythonPool.class);
            // an application that configures micronaut.executors.io.virtual fails to start; one that replaces
            // the io executor bean with a virtual one does not, and its calls must still complete
            PythonApplicationRuntime runtime = applicationContext.getBean(PythonApplicationRuntime.class);
            runtime.pooledExecutorServiceProvider(new BeanProvider<>() {
                @Override
                public ExecutorService get() {
                    return virtualIo;
                }

                @Override
                public boolean isResolvable() {
                    return true;
                }
            });
            PythonPooledInstance holder = PythonPooledInstance.producedBy("Test", context -> context.eval(PYTHON, """
                class Probe:
                    async def answer(self):
                        return 42
                Probe()
                """));
            AtomicReference<Object> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();

            // the I/O worker is itself a virtual thread: offloading from it again would never reach Python
            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    result.set(PythonPooledRuntime.invokePooledInstanceAsync(holder, "answer")
                        .toCompletableFuture()
                        .get(20, TimeUnit.SECONDS));
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            caller.join(TimeUnit.SECONDS.toMillis(30));

            assertFalse(caller.isAlive(), "the call was offloaded again and again");
            assertNull(failure.get());
            assertEquals(42, ((Number) result.get()).intValue());
            // the default platform executor would answer 42 too: the call must have gone to the virtual one
            assertTrue(virtualIoTasks.get() > 0, "the call did not run on the virtual io executor");
        }
    }

    @Test
    void aVirtualThreadHoldingAPooledContextRunsANestedCallInIt() throws Exception {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            PythonPooledInstance holder = PythonPooledInstance.producedBy("Test", context -> context.eval(PYTHON, """
                class Probe:
                    async def answer(self):
                        return 42
                Probe()
                """));
            AtomicReference<Object> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<Context> held = new AtomicReference<>();

            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    // the caller holds the only pooled context: a call offloaded to another thread would
                    // wait for that context while the caller waits for the call
                    result.set(pool.withContext(context -> {
                        held.set(context);
                        try {
                            return PythonPooledRuntime.invokePooledInstanceAsync(holder, "answer")
                                .toCompletableFuture()
                                .get(20, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    }));
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            caller.join(TimeUnit.SECONDS.toMillis(60));

            assertFalse(caller.isAlive(), "the nested call deadlocked");
            assertNull(failure.get());
            assertEquals(42, ((Number) result.get()).intValue());
            assertFalse(held.get() == PythonContextRuntime.getContext(), "the caller held a pooled context");
        }
    }
}
