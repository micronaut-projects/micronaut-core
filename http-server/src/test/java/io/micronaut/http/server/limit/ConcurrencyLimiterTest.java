package io.micronaut.http.server.limit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyLimiterTest {

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService completions = Executors.newCachedThreadPool();

    @AfterEach
    void stop() {
        scheduler.shutdownNow();
        completions.shutdownNow();
    }

    @Test
    void rejectsWhenFullWithoutWaiting() {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        assertNotNull(permit);
        assertNull(limiter.acquire("k").join());
        assertEquals(new ConcurrencyLimiterSnapshot(1, 0, 1, 1), limiter.snapshot());
        limiter.release(permit);
        // a second release of the same permit does nothing
        limiter.release(permit);
        assertEquals(new ConcurrencyLimiterSnapshot(0, 0, 1, 1), limiter.snapshot());
        assertNotNull(limiter.acquire("k").join());
    }

    @Test
    void keysHaveIndependentLimits() {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> scheduler, completions);
        assertNotNull(limiter.acquire("a").join());
        assertNotNull(limiter.acquire("b").join());
        assertNull(limiter.acquire("a").join());
        assertEquals(2, limiter.snapshot().inUse());
    }

    @Test
    void waiterTimesOut() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(50), () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CompletableFuture<ConcurrencyLimiter.Permit> waiter = limiter.acquire("k");
        assertFalse(waiter.isDone());
        assertEquals(1, limiter.snapshot().waiting());
        assertNull(waiter.get(5, TimeUnit.SECONDS));
        assertEquals(new ConcurrencyLimiterSnapshot(1, 0, 1, 1), limiter.snapshot());
        limiter.release(permit);
        assertTrue(limiter.awaitIdle(Duration.ofSeconds(5)).get(5, TimeUnit.SECONDS));
    }

    @Test
    void cancelledWaiterLeavesTheQueue() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofSeconds(30), () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CompletableFuture<ConcurrencyLimiter.Permit> abandoned = limiter.acquire("k");
        CompletableFuture<ConcurrencyLimiter.Permit> next = limiter.acquire("k");
        assertEquals(2, limiter.snapshot().waiting());
        abandoned.cancel(false);
        assertEquals(1, limiter.snapshot().waiting());
        limiter.release(permit);
        // the permit skips the cancelled waiter
        ConcurrencyLimiter.Permit handedOver = next.get(5, TimeUnit.SECONDS);
        assertNotNull(handedOver);
        assertEquals(new ConcurrencyLimiterSnapshot(1, 0, 0, 1), limiter.snapshot());
        limiter.release(handedOver);
        assertTrue(limiter.awaitIdle(Duration.ZERO).join());
    }

    @Test
    void permitIsPassedOnWhenWaitersAreCancelledConcurrently() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofSeconds(30), () -> scheduler, completions);
        ExecutorService workers = Executors.newFixedThreadPool(4);
        try {
            for (int i = 0; i < 500; i++) {
                ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
                CompletableFuture<ConcurrencyLimiter.Permit> cancelled = limiter.acquire("k");
                CompletableFuture<ConcurrencyLimiter.Permit> survivor = limiter.acquire("k");
                // cancel the first waiter while the permit is released, racing the hand-over
                CompletableFuture<?> cancel = CompletableFuture.runAsync(() -> cancelled.cancel(false), workers);
                CompletableFuture<?> release = CompletableFuture.runAsync(() -> limiter.release(permit), workers);
                CompletableFuture.allOf(cancel, release).get(5, TimeUnit.SECONDS);
                ConcurrencyLimiter.Permit first = cancelled.isCancelled() ? survivor.get(5, TimeUnit.SECONDS) : cancelled.join();
                assertNotNull(first);
                limiter.release(first);
                if (!cancelled.isCancelled()) {
                    limiter.release(survivor.get(5, TimeUnit.SECONDS));
                }
                assertEquals(new ConcurrencyLimiterSnapshot(0, 0, 0, 1), limiter.snapshot(), "iteration " + i);
            }
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void expiredWaiterIsNotHandedThePermitWhenItsTimerIsLate() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(20), () -> busy, completions);
            ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
            CompletableFuture<ConcurrencyLimiter.Permit> late = limiter.acquire("k");
            Thread.sleep(50);
            // the timer cannot run, but the deadline passed: the waiter is rejected, not handed the permit
            limiter.release(permit);
            assertNull(late.get(5, TimeUnit.SECONDS));
            assertEquals(new ConcurrencyLimiterSnapshot(0, 0, 1, 1), limiter.snapshot());
        } finally {
            busy.shutdownNow();
        }
    }

    @Test
    void expiredWaitersLeaveTheQueueWhenOthersArriveAndTheirTimersAreLate() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(20), () -> busy, completions);
            assertNotNull(limiter.acquire("k").join());
            List<CompletableFuture<ConcurrencyLimiter.Permit>> expired = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                expired.add(limiter.acquire("k"));
            }
            Thread.sleep(50);
            CompletableFuture<ConcurrencyLimiter.Permit> fresh = limiter.acquire("k");
            for (CompletableFuture<ConcurrencyLimiter.Permit> waiter : expired) {
                assertNull(waiter.get(5, TimeUnit.SECONDS));
            }
            assertFalse(fresh.isDone());
            assertEquals(new ConcurrencyLimiterSnapshot(1, 1, 10, 1), limiter.snapshot());
        } finally {
            busy.shutdownNow();
        }
    }

    @Test
    void rejectionsOfExpiredWaitersDoNotRunOnTheThreadThatFoundThem() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(20), () -> busy, completions);
            ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
            CountDownLatch unblock = new CountDownLatch(1);
            // a rejection handler that blocks, e.g. on the event loop that released the permit
            CompletableFuture<Thread> rejectedOn = limiter.acquire("k").thenApply(rejected -> {
                try {
                    unblock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return Thread.currentThread();
            });
            CompletableFuture<ConcurrencyLimiter.Permit> second = limiter.acquire("k");
            Thread.sleep(50);
            Thread releasing;
            try {
                // the release returns although the first handler blocks, and the second is rejected too
                releasing = CompletableFuture.supplyAsync(() -> {
                    limiter.release(permit);
                    return Thread.currentThread();
                }, completions).get(5, TimeUnit.SECONDS);
                assertNull(second.get(5, TimeUnit.SECONDS));
            } finally {
                unblock.countDown();
            }
            assertTrue(rejectedOn.get(5, TimeUnit.SECONDS) != releasing, "the rejection ran on the releasing thread");
        } finally {
            busy.shutdownNow();
        }
    }

    @Test
    void awaitIdleTimesOutWhenTheLimiterDrainsAfterTheDeadlineAndTheTimerIsLate() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> busy, completions);
            ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
            CompletableFuture<Boolean> idle = limiter.awaitIdle(Duration.ofMillis(10));
            Thread.sleep(50);
            limiter.release(permit);
            assertFalse(idle.get(5, TimeUnit.SECONDS));
        } finally {
            busy.shutdownNow();
        }
    }

    @Test
    void awaitIdleIsInTimeWhenTheLimiterDrainsBeforeTheDeadlineAndTheDispatchIsSlow() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        AtomicBoolean slow = new AtomicBoolean();
        // the dispatch of each completion takes long, e.g. under load
        Executor slowCompletions = command -> {
            if (slow.get()) {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            completions.execute(command);
        };
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(20), () -> busy, slowCompletions);
            ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
            CompletableFuture<ConcurrencyLimiter.Permit> expired = limiter.acquire("k");
            Thread.sleep(50);
            CompletableFuture<Boolean> idle = limiter.awaitIdle(Duration.ofMillis(200));
            slow.set(true);
            // drains well before the deadline, but the rejection of the expired waiter is
            // dispatched first and takes the completion past it
            limiter.release(permit);
            assertNull(expired.get(5, TimeUnit.SECONDS));
            assertTrue(idle.get(5, TimeUnit.SECONDS));
        } finally {
            busy.shutdownNow();
        }
    }

    @Test
    void awaitIdleWithoutTimeoutOnABusyLimiterTimesOutAtOnce() throws Exception {
        ScheduledExecutorService busy = busyScheduler();
        try {
            ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> busy, completions);
            ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
            CompletableFuture<Boolean> idle = limiter.awaitIdle(Duration.ZERO);
            limiter.release(permit);
            assertFalse(idle.get(5, TimeUnit.SECONDS));
            assertTrue(limiter.awaitIdle(Duration.ZERO).join());
        } finally {
            busy.shutdownNow();
        }
    }

    /**
     * @return A scheduler whose only thread is busy, so that no timer runs
     */
    private static ScheduledExecutorService busyScheduler() throws InterruptedException {
        ScheduledExecutorService busy = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch started = new CountDownLatch(1);
        busy.execute(() -> {
            started.countDown();
            try {
                Thread.sleep(Long.MAX_VALUE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        started.await();
        return busy;
    }

    @Test
    void blockingAwaitIdleCallbackDoesNotStallTheTimeoutsOfWaiters() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofMillis(50), () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CountDownLatch callbackRuns = new CountDownLatch(1);
        CountDownLatch unblock = new CountDownLatch(1);
        // hold the timer until the callback is registered, so that the timeout cannot complete
        // the wait before, which would run the callback here, on the test thread
        CountDownLatch registered = new CountDownLatch(1);
        scheduler.execute(() -> {
            try {
                registered.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        // an application callback that blocks, run when awaitIdle times out on the timer
        limiter.awaitIdle(Duration.ofMillis(10)).thenRun(() -> {
            callbackRuns.countDown();
            try {
                unblock.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        registered.countDown();
        try {
            assertTrue(callbackRuns.await(5, TimeUnit.SECONDS));
            CompletableFuture<ConcurrencyLimiter.Permit> waiter = limiter.acquire("k");
            // the timer is free to reject the waiter at its deadline, with no other traffic
            assertNull(waiter.get(5, TimeUnit.SECONDS));
            assertEquals(1, limiter.snapshot().rejected());
        } finally {
            unblock.countDown();
            limiter.release(permit);
        }
    }

    @Test
    void awaitIdleCallbackDoesNotRunOnTheReleasingThread() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CompletableFuture<Thread> callbackThread = limiter.awaitIdle(Duration.ofSeconds(5)).thenApply(idle -> Thread.currentThread());
        limiter.release(permit);
        Thread callback = callbackThread.get(5, TimeUnit.SECONDS);
        assertTrue(callback != Thread.currentThread(), "the callback ran on the releasing thread");
    }

    @Test
    void idleWaitersAreCompletedIndependently() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CompletableFuture<Boolean> first = limiter.awaitIdle(Duration.ofSeconds(30));
        CompletableFuture<Boolean> second = limiter.awaitIdle(Duration.ofSeconds(30));
        // a callback of the first waits for the second: it must not keep the second from completing
        CompletableFuture<Boolean> firstThenSecond = first.thenApply(idle -> second.join());
        limiter.release(permit);
        assertTrue(firstThenSecond.get(5, TimeUnit.SECONDS));
        assertTrue(second.get(5, TimeUnit.SECONDS));
    }

    @Test
    void cancelledIdleWaitsDoNotAccumulate() {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ZERO, () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        for (int i = 0; i < 1000; i++) {
            limiter.awaitIdle(Duration.ofHours(1)).cancel(false);
        }
        CompletableFuture<Boolean> timedOut = limiter.awaitIdle(Duration.ofHours(1));
        timedOut.completeExceptionally(new TimeoutException());
        assertEquals(0, limiter.idleWaiterCount());
        limiter.release(permit);
    }

    @Test
    void closeSettlesPendingWaits() throws Exception {
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", 1, Duration.ofHours(1), () -> scheduler, completions);
        ConcurrencyLimiter.Permit permit = limiter.acquire("k").join();
        CompletableFuture<ConcurrencyLimiter.Permit> waiter = limiter.acquire("k");
        CompletableFuture<Boolean> idle = limiter.awaitIdle(Duration.ofHours(1));
        limiter.close();
        assertNull(waiter.get(5, TimeUnit.SECONDS));
        assertFalse(idle.get(5, TimeUnit.SECONDS));
        assertEquals(new ConcurrencyLimiterSnapshot(1, 0, 1, 1), limiter.snapshot());
        // a closed limiter waits no more: a request is rejected at once
        CompletableFuture<ConcurrencyLimiter.Permit> afterClose = limiter.acquire("k");
        assertTrue(afterClose.isDone());
        assertNull(afterClose.join());
        CompletableFuture<Boolean> idleAfterClose = limiter.awaitIdle(Duration.ofHours(1));
        assertTrue(idleAfterClose.isDone());
        assertFalse(idleAfterClose.join());
        // the permits in use are released as usual
        limiter.release(permit);
        assertTrue(limiter.awaitIdle(Duration.ZERO).join());
    }

    @Test
    void invalidConfigurationIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyLimiter("test", 0, Duration.ZERO, () -> scheduler, completions));
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyLimiter("test", 1, Duration.ofSeconds(-1), () -> scheduler, completions));
    }

    @Test
    void neverExceedsTheLimitUnderContention() throws Exception {
        int limit = 4;
        ConcurrencyLimiter limiter = new ConcurrencyLimiter("test", limit, Duration.ofSeconds(30), () -> scheduler, completions);
        int keys = 3;
        AtomicIntegerArray active = new AtomicIntegerArray(keys);
        AtomicIntegerArray maxActive = new AtomicIntegerArray(keys);
        ExecutorService workers = Executors.newFixedThreadPool(16);
        try {
            List<CompletableFuture<Void>> calls = new ArrayList<>();
            for (int i = 0; i < 2000; i++) {
                int key = i % keys;
                calls.add(CompletableFuture.supplyAsync(() -> limiter.acquire(key), workers)
                    .thenCompose(acquired -> acquired)
                    .thenAcceptAsync(permit -> {
                        assertNotNull(permit);
                        int now = active.incrementAndGet(key);
                        maxActive.accumulateAndGet(key, now, Math::max);
                        Thread.onSpinWait();
                        active.decrementAndGet(key);
                        limiter.release(permit);
                    }, workers));
            }
            CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }
        for (int key = 0; key < keys; key++) {
            assertTrue(maxActive.get(key) <= limit, "at most the limit may run at once for key " + key + ", but " + maxActive.get(key) + " did");
        }
        assertEquals(new ConcurrencyLimiterSnapshot(0, 0, 0, limit), limiter.snapshot());
        assertTrue(limiter.awaitIdle(Duration.ZERO).join());
    }
}
