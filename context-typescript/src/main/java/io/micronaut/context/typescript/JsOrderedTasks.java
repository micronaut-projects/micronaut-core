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
import java.util.concurrent.RejectedExecutionException;

/**
 * The tasks one source hands a loop, which run in the order they were handed: the signals of a publisher, or what
 * the response of a request brings. A loop that waits for another runs what other threads hand it as it waits, and
 * a task handed then would run before one that was queued before the wait began: the end of a body before its last
 * part, or the second item of a publisher before the first. The tasks of a source are kept here instead, and the
 * loop is handed, for each, a task that runs the first of them that is left: none overtakes one handed before it,
 * wherever the loop runs what it was handed, and where the loop does not wait each runs where it would have.
 */
@Internal
final class JsOrderedTasks {

    private final JsEventLoop loop;
    // what is left to run, read and written with the lock of this object
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();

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
            tasks.add(carried);
        }
        try {
            loop.resume(null, this::runFirst);
        } catch (RejectedExecutionException e) {
            synchronized (this) {
                tasks.removeLastOccurrence(carried);
            }
            throw e;
        }
    }

    private void runFirst() {
        Runnable first;
        synchronized (this) {
            first = tasks.poll();
        }
        if (first != null) {
            first.run();
        }
    }
}
