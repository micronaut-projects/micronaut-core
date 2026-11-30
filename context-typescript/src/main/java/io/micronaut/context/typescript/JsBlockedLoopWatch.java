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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Warns where an event loop does not come back: JavaScript that does not return, or a Java call it makes that blocks,
 * holds up every request of the loop. A thread of its own hands each loop a task that does nothing, and looks whether
 * the loop has run it. The loops themselves do nothing for it but run that task, so a call costs what it cost.
 */
@Internal
final class JsBlockedLoopWatch implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(JsBlockedLoopWatch.class);

    private final long limitNanos;
    private final List<Probe> probes = new ArrayList<>();
    private final ScheduledThreadPoolExecutor watcher;

    /**
     * @param loops What runs the tasks of each loop, by the name of the loop
     * @param limit How long a loop may take to come back before a warning
     */
    JsBlockedLoopWatch(List<Loop> loops, Duration limit) {
        this.limitNanos = limit.toNanos();
        loops.forEach(loop -> probes.add(new Probe(loop)));
        this.watcher = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "typescript-loop-watch");
            thread.setDaemon(true);
            return thread;
        });
        long period = Math.max(1, limit.toMillis() / 2);
        watcher.scheduleWithFixedDelay(this::look, period, period, TimeUnit.MILLISECONDS);
    }

    private void look() {
        long now = System.nanoTime();
        for (Probe probe : probes) {
            try {
                probe.look(now, limitNanos);
            } catch (RejectedExecutionException e) {
                // the loop takes no more tasks: the application stops
                probe.ended = true;
            } catch (RuntimeException e) {
                // a watch that fails must not end the watching of the other loops
                LOG.warn("Cannot watch the event loop [{}]: {}", probe.loop.name(), e.toString());
                probe.ended = true;
            }
        }
    }

    @Override
    public void close() {
        watcher.shutdownNow();
    }

    /**
     * An event loop as the watch sees it.
     *
     * @param name What the loop is called until its thread is known
     * @param executor Runs a task on the thread of the loop
     */
    record Loop(String name, Executor executor) {
    }

    // The task a loop was last handed, and when. Read and written by the thread of the watch alone, but for the thread
    // of the loop and the time the task ran, which the loop sets.
    private static final class Probe {
        private final Loop loop;
        private final AtomicReference<@Nullable Thread> thread = new AtomicReference<>();
        private volatile boolean ran = true;
        private long sentAt;
        private boolean warned;
        private boolean ended;

        Probe(Loop loop) {
            this.loop = loop;
        }

        void look(long now, long limitNanos) {
            if (ended) {
                return;
            }
            if (ran) {
                if (warned) {
                    LOG.warn("The event loop [{}] is back after {} ms", name(), TimeUnit.NANOSECONDS.toMillis(now - sentAt));
                    warned = false;
                }
                ran = false;
                sentAt = now;
                loop.executor().execute(() -> {
                    thread.set(Thread.currentThread());
                    ran = true;
                });
            } else if (!warned && now - sentAt > limitNanos) {
                warned = true;
                Thread blocked = thread.get();
                StringBuilder stack = new StringBuilder();
                if (blocked != null) {
                    for (StackTraceElement frame : blocked.getStackTrace()) {
                        stack.append("\n\tat ").append(frame);
                    }
                }
                LOG.warn("The event loop [{}] has not come back for {} ms: JavaScript that does not return, or a Java call it makes that blocks, holds up every "
                    + "request of the loop. Return a promise, or mark the method with @ExecuteOn. The thread of the loop is at:{}",
                    name(), TimeUnit.NANOSECONDS.toMillis(now - sentAt), stack.isEmpty() ? " (not known yet)" : stack);
            }
        }

        private String name() {
            Thread known = thread.get();
            return known != null ? known.getName() : loop.name();
        }
    }
}
