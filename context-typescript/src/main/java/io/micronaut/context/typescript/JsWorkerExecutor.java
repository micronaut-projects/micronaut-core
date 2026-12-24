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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * What a worker context runs on: the threads of an executor, one at a time. An event loop is one thread for its whole
 * life. A worker has none of its own: a thread of the executor enters it for one call, which may block, and leaves it
 * again, and what is left for the worker to do later, such as going on after an {@code await}, is done by whichever
 * thread of the executor takes it.
 *
 * <ul>
 * <li>A thread that calls a method enters the worker itself, with {@link #enter()} or {@link #tryEnter()}, and runs
 * the call. Nothing changes threads, and an executor of few threads is not asked for a second one to run what the
 * first waits for.</li>
 * <li>A task given to {@link #execute(Runnable)} is kept, and the executor is asked for a thread that enters the
 * worker and runs what is kept, in the order it was given.</li>
 * <li>A timer is kept by a scheduler that only hands the task over when it is due.</li>
 * </ul>
 */
@Internal
final class JsWorkerExecutor extends AbstractExecutorService implements ScheduledExecutorService {

    static final String CLOSED = "The application has closed its JavaScript contexts";

    private static final Logger LOG = LoggerFactory.getLogger(JsWorkerExecutor.class);

    private final Executor executor;
    private final Supplier<ScheduledExecutorService> timers;
    // held by the thread that is in the context
    private final ReentrantLock entered = new ReentrantLock();
    // what that thread was in each time it entered, which only it reads and writes
    private final List<@Nullable JsEventLoop> callers = new ArrayList<>(1);
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    // held to take a task and to shut down, so that a task is taken before the shutdown or refused
    private final Object accepting = new Object();
    // whether the executor has been asked for a thread to run what is kept
    private final AtomicBoolean asked = new AtomicBoolean();
    private final AtomicReference<@Nullable JsEventLoop> worker = new AtomicReference<>();
    private volatile boolean shutdown;

    /**
     * @param executor The executor whose threads enter the worker
     * @param timers Gives the scheduler that keeps the timers, when the first one is started
     */
    JsWorkerExecutor(Executor executor, Supplier<ScheduledExecutorService> timers) {
        this.executor = executor;
        this.timers = timers;
    }

    /**
     * Names the context, once the thread that first entered has created it.
     *
     * @param worker The worker
     */
    void worker(JsEventLoop worker) {
        this.worker.set(worker);
    }

    /**
     * Enters the worker, waiting for the thread that is in it to leave. The calling thread is the worker's thread
     * until it calls {@link #leave()}.
     *
     * @throws IllegalStateException If the worker is shut down, also where that happens while the thread waits
     */
    void enter() {
        if (!enterUnlessShutDown()) {
            throw new IllegalStateException(CLOSED);
        }
    }

    private boolean enterUnlessShutDown() {
        entered.lock();
        if (shutdown) {
            // the context is closed, or about to be by the thread that shut the worker down
            entered.unlock();
            return false;
        }
        entered();
        return true;
    }

    private void entered() {
        callers.add(JsEventLoop.current());
        JsEventLoop.entered(worker.get());
    }

    /**
     * Enters a worker that is shut down, to close its context, waiting for the thread that is in it to leave. No
     * other thread enters it any more.
     *
     * @param timeout How long to wait for that thread
     * @param unit The unit of the time
     * @return Whether the calling thread is now the worker's thread, until it calls {@link #leave()}
     * @throws InterruptedException If the calling thread is interrupted as it waits
     */
    boolean enterToClose(long timeout, TimeUnit unit) throws InterruptedException {
        if (!shutdown || !entered.tryLock(timeout, unit)) {
            return false;
        }
        entered();
        return true;
    }

    /**
     * Enters the worker if no thread is in it, it has nothing left to do and it is not shut down.
     *
     * @return Whether the calling thread is now the worker's thread
     */
    boolean tryEnter() {
        if (shutdown || !tasks.isEmpty() || !entered.tryLock()) {
            return false;
        }
        if (shutdown) {
            entered.unlock();
            return false;
        }
        entered();
        return true;
    }

    /**
     * Leaves the worker. What was given to it meanwhile is run by a thread of the executor.
     */
    void leave() {
        // what the thread was in is what it goes back to: the event loop that closes another application, for one
        JsEventLoop caller = callers.remove(callers.size() - 1);
        JsEventLoop.left(callers.isEmpty() ? worker.get() : null, caller);
        entered.unlock();
        ask();
    }

    /**
     * @return Whether a thread is in the worker or it has something left to do
     */
    boolean busy() {
        return entered.isLocked() || !tasks.isEmpty();
    }

    @Override
    public void execute(Runnable task) {
        // with what shuts the worker down: a task is refused here, or it is among those the shutdown hands back,
        // and never kept by a worker that runs nothing any more
        synchronized (accepting) {
            if (shutdown) {
                throw new RejectedExecutionException(CLOSED);
            }
            tasks.add(task);
        }
        ask();
    }

    private void ask() {
        if (!tasks.isEmpty() && asked.compareAndSet(false, true)) {
            try {
                executor.execute(this::runKept);
            } catch (RejectedExecutionException e) {
                // the executor has shut down, and with it what ran on it
                asked.set(false);
            }
        }
    }

    private void runKept() {
        if (!enterUnlessShutDown()) {
            // what was kept went as the worker was shut down
            asked.set(false);
            return;
        }
        try {
            Runnable task;
            while ((task = tasks.poll()) != null) {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    // a task reports its own failure to whoever waits for it: the next one still runs
                    LOG.warn("A task of a worker context failed", e);
                }
            }
        } finally {
            asked.set(false);
            leave();
        }
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
        return timers.get().schedule(() -> execute(command), delay, unit);
    }

    @Override
    public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
        throw new UnsupportedOperationException("A worker context schedules tasks that return nothing");
    }

    @Override
    public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period, TimeUnit unit) {
        return timers.get().scheduleAtFixedRate(() -> execute(command), initialDelay, period, unit);
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
        return timers.get().scheduleWithFixedDelay(() -> execute(command), initialDelay, delay, unit);
    }

    @Override
    public void shutdown() {
        synchronized (accepting) {
            shutdown = true;
        }
    }

    @Override
    public List<Runnable> shutdownNow() {
        List<Runnable> left = new ArrayList<>();
        synchronized (accepting) {
            shutdown = true;
            Runnable task;
            while ((task = tasks.poll()) != null) {
                left.add(task);
            }
        }
        return left;
    }

    @Override
    public boolean isShutdown() {
        return shutdown;
    }

    @Override
    public boolean isTerminated() {
        return shutdown && !busy();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        if (!shutdown) {
            return false;
        }
        if (entered.tryLock(timeout, unit)) {
            entered.unlock();
            return true;
        }
        return false;
    }
}
