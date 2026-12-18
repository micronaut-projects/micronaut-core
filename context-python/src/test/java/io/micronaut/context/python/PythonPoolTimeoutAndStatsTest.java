/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.python;

import io.micronaut.context.ApplicationContext;
import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PythonPoolTimeoutAndStatsTest {

    @Test
    void maxWaitTimesOutUnderContentionTracksWaitingAndRecovers() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonPoolConfiguration.PREFIX + ".size", 1,
            PythonPoolConfiguration.PREFIX + ".prestart", 0,
            PythonPoolConfiguration.PREFIX + ".max-wait", "60ms"
        ))) {
            PythonPool pool = context.getBean(PythonPool.class);
            PythonPoolEndpoint endpoint = new PythonPoolEndpoint(pool);
            // build the only context before the contention: a cold GraalPy context can take longer to
            // start than the deadlines below, which are about the borrow, not about startup
            pool.withContext(ctx -> null);

            CountDownLatch holderEntered = new CountDownLatch(1);
            CountDownLatch releaseHolder = new CountDownLatch(1);
            CountDownLatch timedOutObserved = new CountDownLatch(1);
            AtomicReference<Throwable> waiterFailure = new AtomicReference<>();

            Thread holder = new Thread(() -> pool.withContext(ctx -> {
                holderEntered.countDown();
                try {
                    assertTrue(releaseHolder.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "ok";
            }));
            holder.start();
            assertTrue(holderEntered.await(120, TimeUnit.SECONDS));

            PythonPoolStatistics whileHeld = endpoint.statistics();
            assertEquals(1, whileHeld.activeContexts());
            assertEquals(0, whileHeld.idleContexts());
            assertEquals(0, whileHeld.waitingThreads());

            Thread waiter = new Thread(() -> {
                try {
                    pool.withContext(ctx -> "unreachable");
                } catch (Throwable t) {
                    waiterFailure.set(t);
                } finally {
                    timedOutObserved.countDown();
                }
            });
            waiter.start();

            // Wait until waiter enters the pool wait loop or finishes timing out
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            int maxWaitingSeen = 0;
            while (System.nanoTime() < deadline) {
                maxWaitingSeen = Math.max(maxWaitingSeen, endpoint.statistics().waitingThreads());
                if (timedOutObserved.getCount() == 0L) {
                    break;
                }
                Thread.onSpinWait();
            }
            assertTrue(timedOutObserved.await(5, TimeUnit.SECONDS));
            releaseHolder.countDown();
            holder.join(5000);
            waiter.join(5000);

            Throwable failure = waiterFailure.get();
            assertNotNull(failure);
            assertInstanceOf(IllegalStateException.class, failure);
            assertTrue(failure.getMessage().contains("Timed out"), failure.getMessage());

            // Subsequent borrow after contention recovers cleanly
            String recovered = pool.withContext(ctx -> "recovered");
            assertEquals("recovered", recovered);

            PythonPoolStatistics after = endpoint.statistics();
            assertEquals(0, after.activeContexts());
            assertEquals(0, after.waitingThreads());
            assertEquals(1, after.idleContexts());
            assertTrue(after.waits() >= 1);
            assertTrue(after.borrows() >= 4);
            assertTrue(maxWaitingSeen <= 1);
        }
    }

    @Test
    void statisticsTracksWaitingThreadsWhileContended() throws Exception {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonPoolConfiguration.PREFIX + ".size", 1,
            PythonPoolConfiguration.PREFIX + ".prestart", 0,
            PythonPoolConfiguration.PREFIX + ".max-wait", "5s"
        ))) {
            PythonPool pool = context.getBean(PythonPool.class);
            PythonPoolEndpoint endpoint = new PythonPoolEndpoint(pool);
            // build the only context before the contention: a cold GraalPy context can take longer to
            // start than the deadlines below, which are about the borrow, not about startup
            pool.withContext(ctx -> null);

            CountDownLatch holderEntered = new CountDownLatch(1);
            CountDownLatch allowRelease = new CountDownLatch(1);
            CountDownLatch waiterFinished = new CountDownLatch(1);

            Thread holder = new Thread(() -> pool.withContext(ctx -> {
                holderEntered.countDown();
                try {
                    assertTrue(allowRelease.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }));
            holder.start();
            assertTrue(holderEntered.await(120, TimeUnit.SECONDS));

            Thread waiter = new Thread(() -> {
                pool.withContext(ctx -> "served");
                waiterFinished.countDown();
            });
            waiter.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (endpoint.statistics().waitingThreads() < 1 && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            PythonPoolStatistics contended = endpoint.statistics();
            assertEquals(1, contended.activeContexts());
            assertEquals(1, contended.waitingThreads());

            allowRelease.countDown();
            assertTrue(waiterFinished.await(5, TimeUnit.SECONDS));
            holder.join(5000);
            waiter.join(5000);

            PythonPoolStatistics idle = endpoint.statistics();
            assertEquals(0, idle.activeContexts());
            assertEquals(0, idle.waitingThreads());
            assertEquals(1, idle.idleContexts());
        }
    }

    /**
     * A context released after {@code max-wait} expired, while the waiter is reacquiring the pool to
     * fail, is handed to that waiter rather than failing it next to an idle context: {@code max-wait}
     * bounds how long a borrow blocks without a context, as {@code BlockingQueue.poll(timeout)} does.
     */
    @Test
    void contextReleasedAsMaxWaitExpiresServesTheWaiter() throws Exception {
        long maxWaitMillis = 100;
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            PythonPoolConfiguration.PREFIX + ".size", 1,
            PythonPoolConfiguration.PREFIX + ".prestart", 0,
            PythonPoolConfiguration.PREFIX + ".max-wait", maxWaitMillis + "ms"
        ))) {
            PythonPool pool = context.getBean(PythonPool.class);
            Context held = pool.borrow();

            AtomicReference<@Nullable Object> waiterResult = new AtomicReference<>();
            Thread waiter = new Thread(() -> {
                try {
                    waiterResult.set(pool.withContext(ctx -> "served"));
                } catch (Throwable t) {
                    waiterResult.set(t);
                }
            });
            waiter.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
            synchronized (pool) {
                // the count is raised in the same hold of the monitor as the wait. Seen while this thread
                // holds the monitor, the waiter is in wait(), and cannot time out and leave the pool until
                // this thread lets go: its timed wait ends and it blocks re-entering
                while (pool.statistics().waitingThreads() < 1) {
                    assertTrue(waiter.isAlive(), "the borrow must wait for the held context");
                    assertTrue(System.nanoTime() < deadline, "the borrow must wait for the held context");
                    pool.wait(1);
                }
                long expired = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxWaitMillis);
                // holding the monitor past max-wait
                while (System.nanoTime() < expired) {
                    TimeUnit.NANOSECONDS.sleep(Math.max(1L, expired - System.nanoTime()));
                }
                while (waiter.getState() != Thread.State.BLOCKED) {
                    assertTrue(System.nanoTime() < deadline, "the waiter must time out and re-enter the pool");
                    Thread.onSpinWait();
                }
                pool.release(held);
            }
            waiter.join(TimeUnit.SECONDS.toMillis(120));
            assertFalse(waiter.isAlive());
            assertEquals("served", waiterResult.get());

            PythonPoolStatistics after = pool.statistics();
            assertEquals(0, after.activeContexts());
            assertEquals(0, after.waitingThreads());
            assertEquals(1, after.idleContexts());
        }
    }

    @Test
    void compatibilityStatisticsConstructorDefaultsActiveAndWaitingToZero() {
        PythonPoolStatistics legacy = new PythonPoolStatistics(true, 4, 2, 1, 0, 10, 2, 15, 9, false);
        assertEquals(0, legacy.activeContexts());
        assertEquals(0, legacy.waitingThreads());
    }
}
