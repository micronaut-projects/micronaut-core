package io.micronaut.http.server.limit;

import io.micronaut.context.ApplicationContext;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.TaskExecutors;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConcurrencyLimiterRegistryTest {

    @Test
    void waiterIsRejectedAtItsDeadlineWhileTheSharedSchedulerIsBusy() throws Exception {
        try (ApplicationContext ctx = ApplicationContext.run(Map.of(
            "micronaut.server.concurrency-limits.slow.max-concurrent", 1,
            "micronaut.server.concurrency-limits.slow.max-wait-time", "100ms",
            "micronaut.executors.scheduled.core-pool-size", 1
        ))) {
            // keep every thread of the application's scheduler busy, e.g. with long scheduled jobs
            ExecutorService shared = ctx.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.SCHEDULED));
            int threads = 1;
            CountDownLatch busy = new CountDownLatch(threads);
            CountDownLatch done = new CountDownLatch(1);
            for (int i = 0; i < threads; i++) {
                shared.execute(() -> {
                    busy.countDown();
                    try {
                        done.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            try {
                assertEquals(true, busy.await(5, TimeUnit.SECONDS));
                ConcurrencyLimiter limiter = ctx.getBean(ConcurrencyLimiterRegistry.class).getLimiter("slow");
                ConcurrencyLimiter.Permit held = limiter.acquire("k").join();
                assertNotNull(held);
                // the holder stays blocked and no other request arrives: only the timer can reject the waiter
                CompletableFuture<ConcurrencyLimiter.Permit> waiter = limiter.acquire("k");
                CompletableFuture<String> rejectedOn = waiter.thenApply(permit -> Thread.currentThread().getName());
                assertNull(waiter.get(5, TimeUnit.SECONDS));
                // the rejection is handled off the timer, which serves the deadlines of all waiters
                assertFalse(rejectedOn.get(5, TimeUnit.SECONDS).startsWith("concurrency-limit-timer"));
                assertEquals(0, limiter.snapshot().waiting());
                assertEquals(1, limiter.snapshot().rejected());
                limiter.release(held);
            } finally {
                done.countDown();
            }
        }
    }

    @Test
    void waiterIsRejectedAtItsDeadlineWhileTheBlockingExecutorIsSaturated() throws Exception {
        try (ApplicationContext ctx = ApplicationContext.run(Map.of(
            "micronaut.server.concurrency-limits.slow.max-concurrent", 1,
            "micronaut.server.concurrency-limits.slow.max-wait-time", "100ms",
            "micronaut.executors.blocking.type", "fixed",
            "micronaut.executors.blocking.number-of-threads", 1
        ))) {
            // the slow requests that the limit protects occupy the bounded blocking executor
            ExecutorService blocking = ctx.getBean(ExecutorService.class, Qualifiers.byName(TaskExecutors.BLOCKING));
            CountDownLatch busy = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(1);
            blocking.execute(() -> {
                busy.countDown();
                try {
                    done.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertEquals(true, busy.await(5, TimeUnit.SECONDS));
                ConcurrencyLimiter limiter = ctx.getBean(ConcurrencyLimiterRegistry.class).getLimiter("slow");
                ConcurrencyLimiter.Permit held = limiter.acquire("k").join();
                assertNotNull(held);
                CompletableFuture<ConcurrencyLimiter.Permit> waiter = limiter.acquire("k");
                // the rejection is delivered, not only counted, at the deadline
                assertNull(waiter.get(5, TimeUnit.SECONDS));
                limiter.release(held);
            } finally {
                done.countDown();
            }
        }
    }

    @Test
    void closingTheContextSettlesPendingWaits() throws Exception {
        ConcurrencyLimiter limiter;
        CompletableFuture<ConcurrencyLimiter.Permit> waiter;
        CompletableFuture<Boolean> idle;
        try (ApplicationContext ctx = ApplicationContext.run(Map.of(
            "micronaut.server.concurrency-limits.slow.max-concurrent", 1,
            "micronaut.server.concurrency-limits.slow.max-wait-time", "1h"
        ))) {
            limiter = ctx.getBean(ConcurrencyLimiterRegistry.class).getLimiter("slow");
            assertNotNull(limiter.acquire("k").join());
            waiter = limiter.acquire("k");
            idle = limiter.awaitIdle(Duration.ofHours(1));
        }
        // the permit is still held, but the waits do not outlive the timer
        assertNull(waiter.get(5, TimeUnit.SECONDS));
        assertFalse(idle.get(5, TimeUnit.SECONDS));
    }

    @Test
    void noTimerIsStartedAfterTheRegistryClosed() {
        ConcurrencyLimiterRegistry registry;
        try (ApplicationContext ctx = ApplicationContext.run(Map.of(
            "micronaut.server.concurrency-limits.slow.max-concurrent", 1,
            "micronaut.server.concurrency-limits.slow.max-wait-time", "1h"
        ))) {
            registry = ctx.getBean(ConcurrencyLimiterRegistry.class);
            // the timer was never started: the first wait would start it
        }
        // a limiter that paused before asking for the timer is refused, rather than given a timer nothing stops
        assertThrows(RejectedExecutionException.class, registry::timer);
    }
}
