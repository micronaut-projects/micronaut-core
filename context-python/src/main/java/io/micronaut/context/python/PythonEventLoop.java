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
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.graalvm.polyglot.Value;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Event-loop operations required to drive Micronaut-managed Python asyncio tasks.
 */
@Internal
@Experimental
public interface PythonEventLoop {

    /**
     * Used to decide whether Python work can run immediately or must be queued.
     *
     * @return Whether the current thread is this event-loop thread.
     */
    boolean inEventLoop();

    /**
     * Queue a callback for serialized execution on the loop.
     *
     * @param runnable The callback.
     */
    void execute(Runnable runnable);

    /**
     * Queue a callback after the requested delay using loop time.
     *
     * @param runnable The callback.
     * @param delay The delay.
     * @param unit The delay unit.
     * @return The scheduled future.
     */
    ScheduledFuture<?> schedule(Runnable runnable, long delay, TimeUnit unit);

    /**
     * Queue a Python callback for execution on the loop.
     * <p>
     * A loop that owns a GraalPy context runs the callback inside an execution frame of the
     * callback's context, so shutdown waits for callbacks scheduled with {@code call_soon}. The
     * {@link PropagatedContext} of the callback is not captured here: it belongs to the asyncio task
     * that owns the callback, which keeps it in its {@code contextvars} and restores it when the
     * callback runs, so a task resumed by another task (a shared {@code asyncio.Event}) or by a
     * Java thread completing an awaited stage keeps its own context.
     *
     * @param callback The Python callable.
     */
    default void executeCallback(Value callback) {
        execute(callback::executeVoid);
    }

    /**
     * Queue a Python callback after the requested delay using loop time.
     *
     * @param callback The Python callable.
     * @param delay The delay.
     * @param unit The delay unit.
     * @return The scheduled future.
     */
    default ScheduledFuture<?> scheduleCallback(Value callback, long delay, TimeUnit unit) {
        return schedule(callback::executeVoid, delay, unit);
    }

    /**
     * Returns the monotonic time base exposed to Python's asyncio APIs.
     *
     * @return Event-loop time in seconds.
     */
    double time();

    /**
     * Register a listener to be invoked when this event loop terminates so
     * caches keyed by loop identity can release their entries. A loop that
     * cannot report its termination never invokes the listener.
     * <p>
     * The returned handle detaches the listener: an owner that closes before the
     * loop terminates (an application stopped while a shared loop keeps running)
     * runs it so the loop no longer references the owner.
     *
     * @param listener The termination listener.
     * @return A handle that detaches the listener, a no-op when nothing was registered
     * @since 5.3.1
     */
    default Runnable onTermination(Runnable listener) {
        return () -> { };
    }
}
