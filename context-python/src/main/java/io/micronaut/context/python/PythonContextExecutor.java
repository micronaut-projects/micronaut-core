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

import io.micronaut.core.annotation.Experimental;
import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;

import java.util.function.Function;

/**
 * Executes a callback in a Python-owned polyglot context: a pooled context held exclusively when the
 * pool is enabled, otherwise the shared primary context (see {@link #withContext}).
 *
 * <p>The context, and any context-owned {@code Value}, is valid only for the duration of the
 * callback and must not be retained by the callback or its result.</p>
 *
 * @author Micronaut Team
 * @since 5.2.0
 */
@Experimental
@FunctionalInterface
public interface PythonContextExecutor {

    /**
     * Execute a callback in a Python context, held exclusively only when the pool provides it.
     *
     * <p>With the pool enabled, a thread that already holds a pooled context exclusively, such as Java
     * code called from Python running in a borrowed context, gets that context: waiting for a second
     * one could wait forever once every context of the pool is held that way. A thread executing in a
     * context it does not hold alone, such as the shared primary context, or a pooled context that
     * another thread holds (a worker of {@code asyncio.run_in_executor} started by Python running in
     * it), borrows a pooled context of its own. A thread executing Python of a pooled context does not
     * wait for one to be released, since the thread holding that context may be waiting for it: when
     * none is idle it gets a new context beyond the pool's size, closed once the callback returns. A
     * thread running a Python event loop gets the context of that loop.</p>
     *
     * <p>With pooling disabled or context reuse enabled there is no pool: every callback runs in the
     * shared primary context, a caller already executing there included. That context is not held
     * exclusively: callbacks of other threads run in it at the same time. The GraalPy interpreter
     * lock serialises only their Python execution; the Java code of the callbacks runs concurrently,
     * so a callback synchronises any Java state it shares with other callbacks itself.</p>
     *
     * @param callback The callback
     * @param <T> The callback result type
     * @return The callback result, possibly {@code null}
     */
    <T extends @Nullable Object> T withContext(Function<Context, T> callback);

    /**
     * A snapshot of the pool: its sizes, the borrows so far and how long they waited. Executors
     * that are not pools report a disabled pool without contexts.
     *
     * @return The statistics
     * @since 5.2.0
     */
    default PythonPoolStatistics statistics() {
        return new PythonPoolStatistics(false, 0, 0, 0, 0, 0, 0, 0, 0, false);
    }
}
