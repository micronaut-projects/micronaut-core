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
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.HostAccess;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * The worker contexts of an application: for each executor that a method is marked to run on, a few JavaScript
 * contexts that the threads of that executor enter one at a time. JavaScript runs on one thread at a time in a
 * context, so a method that blocks would hold up everything else its event loop serves. In a worker it holds up one
 * context of several, and no event loop.
 *
 * <p>A worker is created when a call finds every worker of its executor taken, until the executor has as many as it
 * may have. It imports the modules it is called for and has its own object of every bean, as an event loop has.</p>
 */
@Internal
final class JsWorkers implements AutoCloseable {

    private final JsEventLoopGroup group;
    private final Engine engine;
    private final JsModuleFileSystem modules;
    private final HostAccess hostAccess;
    private final @Nullable Executor blockingExecutor;
    private final Function<String, ? extends @Nullable Executor> executors;
    private final int most;
    private final Map<String, Pool> pools = new ConcurrentHashMap<>();
    // the workers of every executor, in the order they were created: a worker is numbered after the event loops
    private final List<JsEventLoop> started = new CopyOnWriteArrayList<>();
    private final AtomicInteger numbers = new AtomicInteger();
    private final ReentrantLock creating = new ReentrantLock();
    private @Nullable ScheduledThreadPoolExecutor timers;
    private volatile boolean closed;

    /**
     * @param group The event loops the workers stand beside
     * @param engine The engine the contexts share
     * @param modules The modules the contexts can import
     * @param hostAccess What JavaScript may reach of Java, as the event loops have it
     * @param blockingExecutor Runs the blocking calls of Java, or {@code null} to give each a virtual thread
     * @param executors Finds an executor by its name, or gives {@code null} where the application has none of it
     * @param most How many workers an executor may have
     */
    JsWorkers(JsEventLoopGroup group,
              Engine engine,
              JsModuleFileSystem modules,
              HostAccess hostAccess,
              @Nullable Executor blockingExecutor,
              Function<String, ? extends @Nullable Executor> executors,
              int most) {
        this.group = group;
        this.engine = engine;
        this.modules = modules;
        this.hostAccess = hostAccess;
        this.blockingExecutor = blockingExecutor;
        this.executors = executors;
        this.most = most;
    }

    /**
     * @param executor The name of an executor
     * @return Its workers, or {@code null} where the application has no executor of that name
     */
    @Nullable Pool pool(String executor) {
        Pool known = pools.get(executor);
        if (known == null && !closed) {
            Executor found = executors.apply(executor);
            if (found != null) {
                known = pools.computeIfAbsent(executor, name -> new Pool(name, found));
            }
        }
        return known;
    }

    /**
     * @return The workers that have been created, of every executor
     */
    List<JsEventLoop> started() {
        return started;
    }

    private ScheduledExecutorService timers() {
        creating.lock();
        try {
            if (closed) {
                // a worker that is still busy as the workers close: a scheduler made now would never be shut down
                throw new RejectedExecutionException(JsWorkerExecutor.CLOSED);
            }
            ScheduledThreadPoolExecutor scheduler = timers;
            if (scheduler == null) {
                scheduler = newTimers();
                timers = scheduler;
            }
            return scheduler;
        } finally {
            creating.unlock();
        }
    }

    // The scheduler of the timers of the workers, which is kept until the workers close
    private static ScheduledThreadPoolExecutor newTimers() {
        // it runs no JavaScript: it hands a timer that is due to the worker it belongs to
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "typescript-worker-timers");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    /**
     * Closes the contexts. A worker that a thread is still in is waited for a moment, and then cancelled.
     */
    @Override
    public void close() {
        closed = true;
        creating.lock();
        try {
            ScheduledThreadPoolExecutor scheduler = timers;
            if (scheduler != null) {
                scheduler.shutdownNow();
            }
        } finally {
            creating.unlock();
        }
        for (JsEventLoop worker : started) {
            JsWorkerExecutor executor = worker.worker();
            if (executor == null) {
                continue;
            }
            // from here on no thread enters the worker but this one. A computation it was handed and did not come
            // to is told so: whoever waits for its value would wait for ever
            for (Runnable left : executor.shutdownNow()) {
                JsEventLoop.refuse(left, JsWorkerExecutor.CLOSED);
            }
            boolean idle = false;
            try {
                idle = executor.enterToClose(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (idle) {
                try {
                    worker.close();
                } finally {
                    executor.leave();
                }
            } else {
                worker.cancel();
            }
        }
    }

    /**
     * Makes a call in a worker that has the object to call, and waits for what it gives later, as
     * {@link Pool#waitFor(Function)} does in any worker of an executor.
     *
     * @param worker The worker, which the calling thread is not in
     * @param executor What the threads enter it through
     * @param call Makes the call in the worker, on the calling thread
     * @param <T> The type of what it gives
     * @return What it gave
     * @throws IllegalStateException If the application has closed its contexts
     */
    static <T extends @Nullable Object> T waitFor(JsEventLoop worker, JsWorkerExecutor executor, Function<JsEventLoop, CompletableFuture<T>> call) {
        executor.enter();
        return waitIn(worker, call);
    }

    // Makes a call in a worker the calling thread has entered, which it leaves to wait
    private static <T extends @Nullable Object> T waitIn(JsEventLoop worker, Function<JsEventLoop, CompletableFuture<T>> call) {
        JsWorkerExecutor executor = Pool.executorOf(worker);
        CompletableFuture<T> result;
        try {
            result = call.apply(worker);
        } finally {
            executor.leave();
        }
        executor.runUntil(result);
        return result.join();
    }

    /**
     * The workers of one executor.
     */
    final class Pool {

        private final String name;
        private final Executor executor;
        private final List<JsEventLoop> workers = new CopyOnWriteArrayList<>();
        private final AtomicInteger next = new AtomicInteger();
        private final AtomicReference<@Nullable JsEventLoop> ofTests = new AtomicReference<>();

        private Pool(String name, Executor executor) {
            this.name = name;
            this.executor = executor;
        }

        /**
         * Enters a worker for a call the calling thread waits for: one that no thread is in, or a new one while the
         * executor may have more, and otherwise the next in turn once the thread that is in it has left.
         *
         * @return The worker, which the calling thread leaves with {@link #leave(JsEventLoop)}
         * @throws IllegalStateException If the application has closed its contexts
         */
        JsEventLoop enter() {
            JsEventLoop free = tryEnter();
            if (free != null) {
                return free;
            }
            JsEventLoop taken = workers.get(Math.floorMod(next.getAndIncrement(), workers.size()));
            executorOf(taken).enter();
            return taken;
        }

        /**
         * Enters a worker that no thread is in, or a new one while the executor may have more.
         *
         * @return The worker, which the calling thread leaves with {@link #leave(JsEventLoop)}, or {@code null} when
         *     every worker is taken
         * @throws IllegalStateException If the application has closed its contexts
         */
        @Nullable JsEventLoop tryEnter() {
            requireOpen();
            for (JsEventLoop worker : workers) {
                if (executorOf(worker).tryEnter()) {
                    return worker;
                }
            }
            return create();
        }

        /**
         * @return A worker to hand a task to, which no thread waits for: one with nothing to do if there is one
         * @throws IllegalStateException If the application has closed its contexts
         */
        JsEventLoop next() {
            requireOpen();
            for (JsEventLoop worker : workers) {
                if (!executorOf(worker).busy()) {
                    return worker;
                }
            }
            JsEventLoop created = create();
            if (created != null) {
                leave(created);
                return created;
            }
            return workers.get(Math.floorMod(next.getAndIncrement(), workers.size()));
        }

        /**
         * @param worker A worker the calling thread entered
         */
        void leave(JsEventLoop worker) {
            executorOf(worker).leave();
        }

        /**
         * Makes a call in a worker, and waits for what it gives later. The calling thread runs what the worker is
         * given meanwhile, since it can be the only one of the executor.
         *
         * @param call Makes the call in the worker, on the calling thread
         * @param <T> The type of what it gives
         * @return What it gave
         * @throws IllegalStateException If the application has closed its contexts
         */
        <T extends @Nullable Object> T waitFor(Function<JsEventLoop, CompletableFuture<T>> call) {
            return waitIn(enter(), call);
        }

        /**
         * Gives the worker that the tests marked to run on the executor run in, which is one, as they run on one
         * event loop otherwise: what a test leaves in a static field, the next one finds. It is none of those that
         * other calls are given, so that no call waits for a test that itself waits for the call.
         *
         * @return The worker, to hand tasks to
         * @throws IllegalStateException If the application has closed its contexts
         */
        JsEventLoop ofTests() {
            creating.lock();
            try {
                requireOpen();
                JsEventLoop worker = ofTests.get();
                if (worker == null) {
                    worker = start("worker of the tests of the executor [" + name + "]");
                    ofTests.set(worker);
                    leave(worker);
                }
                return worker;
            } finally {
                creating.unlock();
            }
        }

        // Creates a worker, which the calling thread has entered, unless the executor has as many as it may have
        private @Nullable JsEventLoop create() {
            creating.lock();
            try {
                requireOpen();
                if (workers.size() >= most) {
                    return null;
                }
                JsEventLoop worker = start("worker " + workers.size() + " of the executor [" + name + "]");
                workers.add(worker);
                return worker;
            } finally {
                creating.unlock();
            }
        }

        // Creates a worker, which the calling thread has entered. To be called with the lock that creates workers.
        private JsEventLoop start(String description) {
            JsWorkerExecutor entered = newExecutor();
            entered.enter();
            boolean created = false;
            try {
                JsEventLoop worker = JsEventLoop.worker(engine, entered, modules, hostAccess, group.size() + numbers.getAndIncrement(),
                    blockingExecutor, description);
                entered.worker(worker);
                group.adopt(worker);
                started.add(worker);
                created = true;
                return worker;
            } finally {
                if (!created) {
                    // whatever was thrown, an Error too: the thread is in no worker and holds nothing
                    entered.leave();
                }
            }
        }

        // The executor of a new worker, which the worker keeps until it closes
        private JsWorkerExecutor newExecutor() {
            return new JsWorkerExecutor(executor, JsWorkers.this::timers);
        }

        private void requireOpen() {
            if (closed) {
                throw new IllegalStateException(JsWorkerExecutor.CLOSED);
            }
        }

        private static JsWorkerExecutor executorOf(JsEventLoop worker) {
            JsWorkerExecutor executor = worker.worker();
            if (executor == null) {
                throw new IllegalStateException("Not a worker");
            }
            return executor;
        }

        /**
         * @return The workers created so far
         */
        List<JsEventLoop> workers() {
            return new ArrayList<>(workers);
        }
    }
}
