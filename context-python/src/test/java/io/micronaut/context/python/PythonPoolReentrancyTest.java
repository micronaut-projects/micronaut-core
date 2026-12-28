package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

final class PythonPoolReentrancyTest {

    @Test
    void nestedWithContextRunsInTheContextTheThreadAlreadyHolds() {
        // one context: a nested call that borrowed instead would wait for the context it holds
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            // the pool may create its context on first use
            pool.withContext(ctx -> ctx.eval(PYTHON, "0"));
            int available = pool.availableContextCount();

            Context[] seen = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> pool.withContext(outer ->
                pool.withContext(inner -> new Context[] {outer, inner})));

            assertSame(seen[0], seen[1], "the nested callback must get the context the outer one holds");
            assertEquals(available, pool.availableContextCount(), "the context must be back in the pool");
            assertEquals(3, (int) pool.<Integer>withContext(ctx -> ctx.eval(PYTHON, "1 + 2").asInt()));
        }
    }

    @Test
    void withContextBelowAFrameOfThePrimaryContextRunsInThePooledContextTheThreadHolds() {
        // a withContext callback that calls a static method enters the primary context, and the method calls
        // withContext again: with one context, borrowing would wait for the lease the thread itself holds
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            pool.withContext(ctx -> ctx.eval(PYTHON, "0"));
            Context primary = PythonContextRuntime.getContext();

            Context[] seen = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> pool.withContext(outer ->
                PythonContextRuntime.withPrimaryContext(inPrimary ->
                    pool.withContext(inner -> new Context[] {outer, inner, PythonContextRegistry.currentContext()}))));

            assertNotSame(primary, seen[1], "the nested callback must not get the shared primary context");
            assertSame(seen[0], seen[1], "the nested callback must get the pooled context the thread holds");
            assertSame(seen[1], seen[2], "the held context must be the callback's current one");
            assertEquals(pool.pooledContextCount(), pool.availableContextCount(), "the context must be back in the pool");
        }
    }

    @Test
    void aCallerInAFrameOfThePrimaryContextGetsAPooledContextOfItsOwn() {
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            Context primary = PythonContextRuntime.getContext();

            // the primary context is shared by every thread in a frame of it: withContext promises one
            // the caller holds alone
            Context seen = assertTimeoutPreemptively(Duration.ofSeconds(30), () ->
                PythonContextRuntime.withPrimaryContext(outer -> pool.withContext(inner -> inner)));

            assertNotSame(primary, seen, "a caller in a frame of the primary context must not share it");
            assertEquals(pool.pooledContextCount(), pool.availableContextCount(), "the context must be back in the pool");
        }
    }

    @Test
    void threadsForkedInsideACallbackBorrowContextsOfTheirOwn() {
        // subtasks of a structured task scope inherit the parent's execution frame binding, not its lease:
        // each must borrow a context of its own rather than share the one the parent holds alone
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 3
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            pool.withContext(ctx -> ctx.eval(PYTHON, "0"));

            // the children hold their contexts at the same time, so neither can reuse the other's
            CyclicBarrier bothHolding = new CyclicBarrier(2);
            Context[] seen = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> pool.withContext(outer ->
                PythonContextRuntime.withPrimaryContext(inPrimary -> {
                    Context[] children = forkTwice(() -> pool.withContext(inner -> {
                        try {
                            bothHolding.await(20, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                        return inner;
                    }));
                    return new Context[] {outer, children[0], children[1]};
                })));

            assertNotSame(seen[0], seen[1], "a forked thread must not get the context its parent holds");
            assertNotSame(seen[0], seen[2], "a forked thread must not get the context its parent holds");
            assertNotSame(seen[1], seen[2], "two forked threads must not share a context");
            assertEquals(pool.pooledContextCount(), pool.availableContextCount(), "the contexts must be back in the pool");
        }
    }

    @Test
    void runInExecutorWorkersOfALeasedContextBorrowContextsOfTheirOwn() {
        // the workers execute in the context the caller holds alone, but they do not hold it: each takes
        // an idle context of the pool, as any other caller would
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 3
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            WorkerContexts seen = runInExecutorTwiceWhileHolding(pool);

            assertTrue(pool.pooledContextsSnapshot().containsAll(seen.workers()), "the workers must get pooled contexts");
            assertEquals(3, pool.pooledContextCount());
            assertEquals(pool.pooledContextCount(), pool.availableContextCount(), "the contexts must be back in the pool");
        }
    }

    @Test
    void runInExecutorWorkersDoNotWaitForTheContextTheirCallerHoldsAndAwaits() {
        // one context, held by the caller while it awaits the workers: a worker that waited for a pooled
        // context would wait for that caller, which waits for the worker
        try (ApplicationContext applicationContext = ApplicationContext.run(Map.of(
            "micronaut.python.pool.enabled", true,
            "micronaut.python.pool.size", 1
        ))) {
            PythonPool pool = applicationContext.getBean(PythonPool.class);
            WorkerContexts seen = runInExecutorTwiceWhileHolding(pool);

            assertFalse(pool.pooledContextsSnapshot().contains(seen.workers().get(0)), "a worker must not wait for the held context");
            assertFalse(pool.pooledContextsSnapshot().contains(seen.workers().get(1)), "a worker must not wait for the held context");
            assertEquals(1, pool.pooledContextCount(), "the contexts beyond the target must not join the pool");
            assertEquals(1, pool.availableContextCount(), "the held context must be back in the pool");
            assertEquals(0, pool.overflowContextCount(), "the contexts beyond the target must be closed");
        }
    }

    /**
     * Holds a pooled context and, from Python running in it, awaits two {@code run_in_executor} calls that
     * call back into {@link PythonPool#withContext} at the same time, then checks that the callbacks
     * neither got the held context nor ran in one context together.
     */
    private static WorkerContexts runInExecutorTwiceWhileHolding(PythonPool pool) {
        pool.withContext(ctx -> ctx.eval(PYTHON, "0"));
        // both callbacks are inside withContext at once: two callbacks handed one context would run in it together
        CyclicBarrier bothInside = new CyclicBarrier(2);
        Map<Context, AtomicInteger> inside = new ConcurrentHashMap<>();
        AtomicBoolean overlapped = new AtomicBoolean();
        List<Context> workers = new CopyOnWriteArrayList<>();
        Supplier<String> worker = () -> pool.withContext(inner -> {
            AtomicInteger callbacks = inside.computeIfAbsent(inner, ignored -> new AtomicInteger());
            if (callbacks.incrementAndGet() > 1) {
                overlapped.set(true);
            }
            try {
                workers.add(inner);
                bothInside.await(60, TimeUnit.SECONDS);
                return inner.eval(PYTHON, "'ok'").asString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                callbacks.decrementAndGet();
            }
        });
        Context[] held = new Context[1];
        Object result = assertTimeoutPreemptively(Duration.ofMinutes(2), () -> pool.withContext(outer -> {
            held[0] = outer;
            Value coroutine = outer.eval(PYTHON, """
                import asyncio
                async def offload(worker):
                    loop = asyncio.get_running_loop()
                    both = await asyncio.gather(
                        loop.run_in_executor(None, lambda: worker.get()),
                        loop.run_in_executor(None, lambda: worker.get()),
                    )
                    return "|".join(both)
                offload
                """).execute(worker);
            // no event loop: the coroutine runs on this thread, which holds the context while it awaits the workers
            try {
                return PythonAsyncioRuntime.toCompletionStage(coroutine).toCompletableFuture().get(100, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));

        assertEquals("ok|ok", result);
        assertEquals(2, workers.size());
        // equals, not identity: a worker reached from guest code sees the context through a view of it
        assertFalse(overlapped.get(), "two callbacks ran in one context at the same time");
        assertNotEquals(held[0], workers.get(0), "a worker must not get the context its caller holds");
        assertNotEquals(held[0], workers.get(1), "a worker must not get the context its caller holds");
        assertNotEquals(workers.get(0), workers.get(1), "two workers must not share a context");
        return new WorkerContexts(held[0], workers);
    }

    private record WorkerContexts(Context held, List<Context> workers) {
    }

    /**
     * Runs a task in two subtasks of a {@code StructuredTaskScope}, a preview API in this JDK: called
     * reflectively, since the tests are compiled without preview features and run with them.
     */
    private static Context[] forkTwice(Callable<Context> task) {
        try {
            Class<?> scopeType = Class.forName("java.util.concurrent.StructuredTaskScope");
            Method get = Class.forName("java.util.concurrent.StructuredTaskScope$Subtask").getMethod("get");
            Object scope = scopeType.getMethod("open").invoke(null);
            try {
                Method fork = scopeType.getMethod("fork", Callable.class);
                Object first = fork.invoke(scope, task);
                Object second = fork.invoke(scope, task);
                scopeType.getMethod("join").invoke(scope);
                return new Context[] {(Context) get.invoke(first), (Context) get.invoke(second)};
            } finally {
                scopeType.getMethod("close").invoke(scope);
            }
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("A forked subtask failed", e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
