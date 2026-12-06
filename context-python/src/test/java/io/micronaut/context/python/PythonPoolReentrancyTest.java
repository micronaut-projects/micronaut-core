package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
}
