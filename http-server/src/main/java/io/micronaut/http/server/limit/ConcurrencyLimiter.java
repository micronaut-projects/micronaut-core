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
package io.micronaut.http.server.limit;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * The runtime state of a limit of {@link ConcurrencyLimit}. Get it from
 * {@link ConcurrencyLimiterRegistry} to export metrics, or to wait for the requests in flight to
 * finish during shutdown.
 *
 * <p>With a {@link ConcurrencyLimitKeyResolver}, the limit applies to each key separately, while
 * the counts of the {@link #snapshot()} are totals over all keys.
 *
 * @since 5.4.0
 */
@Experimental
public final class ConcurrencyLimiter {

    private final String name;
    private final int limit;
    private final Duration maxWaitTime;
    private final Supplier<ScheduledExecutorService> scheduler;
    private final Executor completions;

    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Object, KeyState> keys = new HashMap<>();
    private final List<IdleWaiter> idleWaiters = new ArrayList<>();
    private int inUse;
    private int waiting;
    private long rejected;
    /**
     * Whether the limiter is closed: requests no longer wait for a permit, see {@link #close()}.
     */
    private boolean closed;

    /**
     * @param name The name of the limit
     * @param limit The maximum number of requests in flight per key
     * @param maxWaitTime The maximum time a request waits for a permit
     * @param scheduler The scheduler of the wait timeouts, only used with a positive wait time or
     *                  by {@link #awaitIdle}. Its tasks only update this limiter: the
     *                  futures they complete are completed on the completions executor
     * @param completions The executor that completes the futures whose dependents may be
     *                    application code, e.g. of {@link #awaitIdle}, or the handling of a
     *                    rejected request, so that they block neither the timer nor the thread
     *                    that releases a permit. Each completion is a task of its own: the
     *                    executor needs a thread for each, independent of the work the limit
     *                    protects, so that a rejection is delivered at its deadline
     */
    @Internal
    ConcurrencyLimiter(String name, int limit, Duration maxWaitTime, Supplier<ScheduledExecutorService> scheduler, Executor completions) {
        if (limit <= 0) {
            throw new IllegalArgumentException("max-concurrent of concurrency limit " + name + " must be positive, but was " + limit);
        }
        if (maxWaitTime.isNegative()) {
            throw new IllegalArgumentException("max-wait-time of concurrency limit " + name + " must not be negative, but was " + maxWaitTime);
        }
        this.name = name;
        this.limit = limit;
        this.maxWaitTime = maxWaitTime;
        this.scheduler = scheduler;
        this.completions = completions;
    }

    /**
     * @return The name of the limit
     */
    public String getName() {
        return name;
    }

    /**
     * @return The maximum number of requests in flight per request key
     */
    public int getLimit() {
        return limit;
    }

    /**
     * @return The current state of this limiter
     */
    public ConcurrencyLimiterSnapshot snapshot() {
        lock.lock();
        try {
            return new ConcurrencyLimiterSnapshot(inUse, waiting, rejected, limit);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Wait until no request holds or waits for a permit, e.g. during a graceful shutdown: stop
     * accepting new traffic first, e.g. by failing the readiness check, then wait for the requests
     * in flight to drain. A request that is handed a permit by a request that finishes is never
     * seen as idle in between.
     *
     * @param timeout The maximum time to wait
     * @return A future completing with {@code true} once the limiter is idle, or {@code false}
     * once the timeout elapsed first
     */
    public CompletableFuture<Boolean> awaitIdle(Duration timeout) {
        IdleWaiter waiter = new IdleWaiter(System.nanoTime() + timeout.toNanos());
        CompletableFuture<Boolean> idle = waiter.future;
        lock.lock();
        try {
            if (isIdle()) {
                return CompletableFuture.completedFuture(true);
            }
            if (closed || !timeout.isPositive()) {
                // no timer to end the wait, or the timeout elapsed already
                return CompletableFuture.completedFuture(false);
            }
            idleWaiters.add(waiter);
        } finally {
            lock.unlock();
        }
        Future<?> timer;
        try {
            timer = scheduler.get().schedule(() -> {
                boolean removed;
                lock.lock();
                try {
                    removed = idleWaiters.remove(waiter);
                } finally {
                    lock.unlock();
                }
                if (removed) {
                    // else it became idle meanwhile, and is completed with true
                    complete(() -> idle.complete(false));
                }
            }, timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // closed meanwhile, which completed the future
            return idle;
        }
        // a future the caller cancels or completes, e.g. with orTimeout, leaves the waiters
        idle.whenComplete((result, failure) -> {
            timer.cancel(false);
            lock.lock();
            try {
                idleWaiters.remove(waiter);
            } finally {
                lock.unlock();
            }
        });
        return idle;
    }

    /**
     * Settle the waits that the timer would end, before it stops: reject the requests waiting
     * for a permit, and complete the waits for idleness with {@code false}. Afterwards a request
     * no longer waits for a permit, and {@link #awaitIdle} of a busy limiter completes with
     * {@code false} at once. The permits in use are released as usual.
     */
    @Internal
    void close() {
        List<Waiter> waiters = new ArrayList<>();
        List<IdleWaiter> idle;
        lock.lock();
        try {
            closed = true;
            for (KeyState state : keys.values()) {
                waiters.addAll(state.waiters);
                state.waiters.clear();
            }
            waiting -= waiters.size();
            rejected += waiters.size();
            idle = new ArrayList<>(idleWaiters);
            idleWaiters.clear();
        } finally {
            lock.unlock();
        }
        for (Waiter waiter : waiters) {
            complete(() -> waiter.future.complete(null));
        }
        for (IdleWaiter waiter : idle) {
            complete(() -> waiter.future.complete(false));
        }
    }

    /**
     * Take a permit for the given key, waiting up to the maximum wait time for one.
     *
     * @param key The request key
     * @return A future completing with the permit, or with {@code null} if the request is rejected
     */
    @Internal
    CompletableFuture<@Nullable Permit> acquire(Object key) {
        Waiter waiter;
        List<Waiter> expired;
        lock.lock();
        try {
            KeyState state = keys.computeIfAbsent(key, KeyState::new);
            if (state.inUse < limit) {
                state.inUse++;
                inUse++;
                return CompletableFuture.completedFuture(new Permit(state));
            }
            if (!maxWaitTime.isPositive() || closed) {
                rejected++;
                return CompletableFuture.completedFuture(null);
            }
            // the waiters past their deadline leave the queue even if their timers are late, e.g.
            // since the scheduler is busy, so that the queue stays bounded by the wait time
            long now = System.nanoTime();
            expired = removeExpired(state, now);
            waiter = new Waiter(state, now + maxWaitTime.toNanos());
            state.waiters.add(waiter);
            waiting++;
        } finally {
            lock.unlock();
        }
        reject(expired);
        Future<?> timer;
        try {
            timer = scheduler.get().schedule(() -> timeOut(waiter), maxWaitTime.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // closed meanwhile, which rejected the waiter
            return waiter.future;
        }
        waiter.future.whenComplete((permit, failure) -> {
            timer.cancel(false);
            if (waiter.future.isCompletedExceptionally()) {
                abandon(waiter);
            }
        });
        return waiter.future;
    }

    /**
     * Drop a waiter whose future was cancelled or failed, e.g. since its client went away. A
     * waiter that was handed a permit meanwhile is not in the queue anymore: {@link #release}
     * passes the permit on, since the completed future does not take it.
     *
     * @param waiter The waiter
     */
    private void abandon(Waiter waiter) {
        List<IdleWaiter> idle;
        lock.lock();
        try {
            if (!waiter.state.waiters.remove(waiter)) {
                return;
            }
            waiting--;
            idle = takeIdleWaiters();
        } finally {
            lock.unlock();
        }
        completeIdle(idle);
    }

    private void timeOut(Waiter waiter) {
        lock.lock();
        try {
            if (!waiter.state.waiters.remove(waiter)) {
                return; // handed a permit already
            }
            waiting--;
            rejected++;
        } finally {
            lock.unlock();
        }
        // the rejection is handled off the timer, which serves the deadlines of all waiters
        complete(() -> waiter.future.complete(null));
    }

    /**
     * Give back a permit, handing it over to the request that waits longest for one of its key.
     * Releasing a permit again does nothing.
     *
     * @param permit The permit
     */
    @Internal
    void release(Permit permit) {
        if (!permit.released.compareAndSet(false, true)) {
            return;
        }
        KeyState state = permit.state;
        while (true) {
            Waiter next;
            List<IdleWaiter> idle = null;
            List<Waiter> expired;
            lock.lock();
            try {
                // a waiter past its deadline is rejected, not handed the permit, even if its timer is late
                expired = removeExpired(state, System.nanoTime());
                next = state.waiters.poll();
                if (next != null) {
                    // the permit moves from one request to the other, inUse stays as it is
                    waiting--;
                } else {
                    state.inUse--;
                    inUse--;
                    if (state.inUse == 0) {
                        keys.remove(state.key);
                    }
                    idle = takeIdleWaiters();
                }
            } finally {
                lock.unlock();
            }
            reject(expired);
            if (next == null) {
                completeIdle(idle);
                return;
            }
            if (next.future.complete(new Permit(state))) {
                return;
            }
            // the waiter was cancelled after it was taken from the queue: pass the permit on
        }
    }

    /**
     * Remove the waiters of a key whose deadline passed, counting them as rejected. The waiters
     * of a key wait equally long and are queued in order, so the expired ones are at the head.
     * Called with the lock held.
     *
     * @param state The key
     * @param now The current {@link System#nanoTime()}
     * @return The expired waiters, to {@link #reject} once the lock is released, or {@code null}
     */
    private @Nullable List<Waiter> removeExpired(KeyState state, long now) {
        List<Waiter> expired = null;
        Waiter head;
        while ((head = state.waiters.peek()) != null && now - head.deadline >= 0) {
            state.waiters.poll();
            waiting--;
            rejected++;
            if (expired == null) {
                expired = new ArrayList<>(1);
            }
            expired.add(head);
        }
        return expired;
    }

    private void reject(@Nullable List<Waiter> expired) {
        if (expired != null) {
            // the rejections are handled off the thread that found them, e.g. an event loop, and
            // each on its own, as by the timer
            for (Waiter waiter : expired) {
                complete(() -> waiter.future.complete(null));
            }
        }
    }

    private @Nullable List<IdleWaiter> takeIdleWaiters() {
        if (!isIdle() || idleWaiters.isEmpty()) {
            return null;
        }
        // the limiter drained now, under the lock: a wait whose timeout elapsed before completes
        // with false, even if its timer is late, and one in time with true, however long the
        // dispatch of the completions takes
        long drained = System.nanoTime();
        List<IdleWaiter> idle = new ArrayList<>(idleWaiters);
        idleWaiters.clear();
        for (IdleWaiter waiter : idle) {
            waiter.inTime = drained - waiter.deadline < 0;
        }
        return idle;
    }

    private void completeIdle(@Nullable List<IdleWaiter> idle) {
        if (idle != null) {
            // the dependents of awaitIdle are application code, which must not run on the
            // thread that released the permit, e.g. an event loop. Each future is completed on
            // its own, so that a callback that blocks, e.g. on another of them, delays no other
            for (IdleWaiter waiter : idle) {
                complete(() -> waiter.future.complete(waiter.inTime));
            }
        }
    }

    /**
     * Complete futures on the completions executor, or here if it refuses, e.g. during shutdown.
     *
     * @param completion The completion
     */
    private void complete(Runnable completion) {
        try {
            completions.execute(completion);
        } catch (RejectedExecutionException e) {
            completion.run();
        }
    }

    /**
     * @return The number of pending {@link #awaitIdle} calls, for tests
     */
    int idleWaiterCount() {
        lock.lock();
        try {
            return idleWaiters.size();
        } finally {
            lock.unlock();
        }
    }

    private boolean isIdle() {
        return inUse == 0 && waiting == 0;
    }

    @Override
    public String toString() {
        return "ConcurrencyLimiter(" + name + ", " + snapshot() + ")";
    }

    /**
     * The permits and waiting requests of a request key. It is removed from the map once no
     * request holds a permit of the key: a request waits only while all permits are taken.
     */
    private static final class KeyState {
        final Object key;
        final ArrayDeque<Waiter> waiters = new ArrayDeque<>(0);
        int inUse;

        KeyState(Object key) {
            this.key = key;
        }
    }

    private static final class IdleWaiter {
        /**
         * The {@link System#nanoTime()} at which the wait times out.
         */
        final long deadline;
        final CompletableFuture<Boolean> future = new CompletableFuture<>();
        /**
         * Whether the limiter drained before the deadline, set with the lock held when the
         * waiter is taken from the waiters.
         */
        boolean inTime;

        IdleWaiter(long deadline) {
            this.deadline = deadline;
        }
    }

    private static final class Waiter {
        final KeyState state;
        /**
         * The {@link System#nanoTime()} at which the waiter is rejected.
         */
        final long deadline;
        final CompletableFuture<@Nullable Permit> future = new CompletableFuture<>();

        Waiter(KeyState state, long deadline) {
            this.state = state;
            this.deadline = deadline;
        }
    }

    /**
     * A permit taken from a limiter, released once.
     */
    @Internal
    static final class Permit {
        private final KeyState state;
        private final AtomicBoolean released = new AtomicBoolean();

        private Permit(KeyState state) {
            this.state = state;
        }
    }
}
