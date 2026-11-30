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
import java.util.concurrent.RejectedExecutionException;

/**
 * The tasks one source hands a loop, which run in the order they were handed: the signals of a publisher, or what
 * the response of a request brings. A loop that waits for another runs what other threads hand it as it waits, and
 * a task handed then would run before one that was queued before the wait began: the end of a body before its last
 * part, or the second item of a publisher before the first. The tasks of a source are kept here instead, and the
 * loop is handed one task at a time, which runs the next of them: none overtakes one handed before it, wherever the
 * loop runs it.
 */
@Internal
final class JsOrderedTasks {

    private final JsEventLoop loop;
    // what is left to run, and whether the loop has been handed what runs the next of it, read and written with the
    // lock of this object
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private boolean handed;

    /**
     * @param loop The loop the tasks run on
     */
    JsOrderedTasks(JsEventLoop loop) {
        this.loop = loop;
    }

    /**
     * Runs a task on the loop's thread, after those this source handed before.
     *
     * @param context The propagated context the task runs with, or {@code null} for none
     * @param task The task
     * @throws RejectedExecutionException If the loop takes no more tasks
     */
    void execute(@Nullable PropagatedContext context, Runnable task) {
        Runnable carried = JsPropagation.carry(context, task);
        synchronized (this) {
            if (!loop.accepts()) {
                throw new RejectedExecutionException("The event loop has closed");
            }
            tasks.add(carried);
            if (handed) {
                return;
            }
            handed = true;
        }
        hand();
    }

    private void hand() {
        try {
            loop.resume(null, this::runNext);
        } catch (RejectedExecutionException e) {
            List<Runnable> left;
            synchronized (this) {
                handed = false;
                left = new ArrayList<>(tasks);
                tasks.clear();
            }
            left.forEach(dropped -> JsEventLoop.refuse(dropped, String.valueOf(e.getMessage())));
            throw e;
        }
    }

    private void runNext() {
        Runnable next;
        synchronized (this) {
            next = tasks.poll();
        }
        try {
            if (next != null) {
                loop.guarded(next);
            }
        } finally {
            boolean more;
            synchronized (this) {
                more = !tasks.isEmpty();
                handed = more;
            }
            if (more) {
                try {
                    hand();
                } catch (RejectedExecutionException e) {
                    // the loop has closed: what is left would never run
                }
            }
        }
    }
}
