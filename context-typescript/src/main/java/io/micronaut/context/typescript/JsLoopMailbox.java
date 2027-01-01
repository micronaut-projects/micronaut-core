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
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/**
 * What other threads hand an event loop. The executor of the loop runs it, or the loop itself where it waits for a
 * call it carried to another loop: that loop may need this one to answer.
 *
 * <p>Two loops that call each other so never wait for ever, nor do any number of them, as long as a loop waits
 * <em>before</em> it hands over the call it waits for. A task that is left in the queue of a loop was handed over
 * before that loop began to wait. Were each of the loops that wait to need such a task of the next, each would have
 * begun to wait before the next did, and the first before itself. {@link #waitFor(Supplier)} takes what hands the
 * call over, and not what it gives, to keep that order.</p>
 */
@Internal
final class JsLoopMailbox {

    private final Executor executor;
    // what other threads hand the loop while it waits, which it runs as it waits
    private final Object waiting = new Object();
    private final ArrayDeque<Runnable> handedWhileWaiting = new ArrayDeque<>();
    // how many waits the loop is in, one inside the other: written under the lock, and read without it by a thread
    // that hands a task over, which takes the lock only where the loop waits
    private volatile int waits;

    /**
     * @param executor Runs a task on the thread of the loop
     */
    JsLoopMailbox(Executor executor) {
        this.executor = executor;
    }

    /**
     * Hands the loop a task from another thread. A loop that waits runs it as it waits, whichever thread hands it
     * over: the loop that is waited for may need it to answer, or a thread which that loop waits for in turn, as it
     * does in a blocking call of Java. The task so runs before those queued before the wait began: the tasks of one
     * source that are to run in order go through {@link JsOrderedTasks}.
     *
     * @param task The task
     * @throws RejectedExecutionException If the loop takes no more tasks
     */
    void hand(Runnable task) {
        if (waits > 0) {
            synchronized (waiting) {
                if (waits > 0) {
                    handedWhileWaiting.add(task);
                    waiting.notifyAll();
                    return;
                }
            }
        }
        executor.execute(task);
    }

    /**
     * Hands a call to another loop and waits for what it gives, on the thread of this loop, which runs what it is
     * handed as it waits.
     *
     * @param handOver Hands the call over, and gives what it will give
     * @param <T> The type of the value
     * @return The value
     * @throws IllegalStateException If the thread is interrupted: the call goes on where it was carried to
     */
    <T extends @Nullable Object> T waitFor(Supplier<CompletableFuture<T>> handOver) {
        synchronized (waiting) {
            waits++;
        }
        CompletableFuture<T> future;
        try {
            future = handOver.get();
            future.whenComplete((ignored, failure) -> {
                synchronized (waiting) {
                    waiting.notifyAll();
                }
            });
            runUntilDone(future);
        } finally {
            stopWaiting();
        }
        return future.join();
    }

    private void runUntilDone(CompletableFuture<?> future) {
        try {
            Runnable next;
            while ((next = next(future)) != null) {
                // no part of the call that waits: it runs without the context of that call, and with its own
                // where it carries one. What an element of the waiting call's context put into the thread, as the
                // diagnostic context of a logger, stays there: only what put it there can take it away
                if (PropagatedContext.exists()) {
                    PropagatedContext.empty().propagate(next);
                } else {
                    next.run();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!future.isDone()) {
                // to wait on without running what is handed over could wait for ever
                throw new IllegalStateException("Interrupted while waiting for a call that was carried to another event loop", e);
            }
        }
    }

    // What the loop was handed next, or null once it has its answer: it goes on at once, and what it was handed
    // since is left for later
    private @Nullable Runnable next(CompletableFuture<?> future) throws InterruptedException {
        synchronized (waiting) {
            while (!future.isDone() && handedWhileWaiting.isEmpty()) {
                waiting.wait();
            }
            return future.isDone() ? null : handedWhileWaiting.poll();
        }
    }

    private void stopWaiting() {
        List<Runnable> left = new ArrayList<>();
        synchronized (waiting) {
            waits--;
            if (waits == 0) {
                left.addAll(handedWhileWaiting);
                handedWhileWaiting.clear();
            }
        }
        // what was handed over as the wait ended runs as any task does, unless the loop has closed meanwhile
        for (Runnable task : left) {
            try {
                executor.execute(task);
            } catch (RejectedExecutionException e) {
                JsEventLoop.refuse(task, String.valueOf(e.getMessage()));
            }
        }
    }
}
