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
import io.micronaut.core.propagation.ThreadBoundPropagation;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.concurrent.Callable;

/**
 * Carries the propagated context of a call of JavaScript across what the call waits for.
 *
 * <p>What follows an {@code await} is a job of the engine, which runs it when the awaited promise is settled, inside
 * whichever task of the loop settles it. The engine tells nobody that it runs a job, so the context cannot be restored
 * for each one. It is restored for the task instead: where the run time settles a promise, for the result of a Java
 * call, a timer or a response, it noted the context when the promise was created, and the task that settles the
 * promise runs with it. The jobs the task sets off, one after the other until the next wait for Java, run inside it.
 * A promise that JavaScript settles is settled by such a task or by the call itself, and so with the same context.
 * The context so follows the tasks of a call. That is right for a call that waits for nothing but its own promises,
 * and it is all there is for JavaScript the build did not compile, as that of a package.</p>
 *
 * <p>A function the build compiled keeps the context to itself. The build writes it to ask for the context of its
 * call as it begins, see {@link #current()}, and to bring that context back each time it goes on after an
 * {@code await}, see {@link #resume(Value)}: so a function that awaited a promise another call settled goes on with
 * its own context, and a context that advice set around one method is that method's after it has waited. What it
 * brought back it lets go of when it waits again and when it ends, as a coroutine does, so nothing is left bound to
 * the thread for the job that runs next.</p>
 *
 * <p>A call without a context has nothing noted and nothing restored.</p>
 */
@Internal
final class JsPropagation {

    private JsPropagation() {
    }

    /**
     * @return The propagated context of the calling thread, or {@code null} where it has none to carry
     */
    static @Nullable PropagatedContext current() {
        PropagatedContext context = PropagatedContext.getOrEmpty();
        return context.isEmpty() ? null : context;
    }

    /**
     * Brings the context of a function back as it goes on after a wait, where the thread has another.
     *
     * @param kept What {@link #current()} answered the function as it began: a context, or nothing
     * @return What the function calls to let go of the context again, or {@code null} where the thread had the
     *     context already and nothing was bound: the case unless calls are interleaved
     */
    static @Nullable ProxyExecutable resume(Value kept) {
        PropagatedContext context = kept.isHostObject() ? kept.asHostObject() : null;
        if (context == current()) {
            return null;
        }
        // bound by one call and unbound by a later one, as a coroutine that is resumed is given its context
        PropagatedContext.Scope bound = ThreadBoundPropagation.bind(context == null ? PropagatedContext.empty() : context);
        return ignored -> {
            bound.close();
            return null;
        };
    }

    /**
     * @param context The context to run with, or {@code null} for none
     * @param task The task
     * @return What runs the task with the context, or the task itself where there is none
     */
    static Runnable carry(@Nullable PropagatedContext context, Runnable task) {
        return context == null ? task : context.wrap(task);
    }

    /**
     * @param context The context to call with, or {@code null} for none
     * @param call The call
     * @param <T> What the call returns
     * @return What makes the call with the context, or the call itself where there is none
     */
    static <T> Callable<T> carry(@Nullable PropagatedContext context, Callable<T> call) {
        return context == null ? call : context.wrap(call);
    }

    /**
     * Runs a task with a context.
     *
     * @param context The context, or {@code null} for none
     * @param task The task
     */
    static void run(@Nullable PropagatedContext context, Runnable task) {
        if (context == null) {
            task.run();
        } else {
            context.propagate(task);
        }
    }

    /**
     * Gives an object of JavaScript whose functions Java calls later the context of the calling thread, so that what
     * they settle continues with it.
     *
     * @param listener The object
     * @return An object whose functions call those of the given one with the context, or the given one where the
     *     thread has none
     */
    static Value listener(Value listener) {
        PropagatedContext context = current();
        return context == null ? listener : listener.getContext().asValue(new Listener(context, listener));
    }

    private record Listener(PropagatedContext context, Value listener) implements ProxyObject {

        @Override
        public Object getMember(String key) {
            return (ProxyExecutable) arguments -> context.propagate(() -> listener.invokeMember(key, (Object[]) arguments));
        }

        @Override
        public Object getMemberKeys() {
            return ProxyArray.fromList(List.copyOf(listener.getMemberKeys()));
        }

        @Override
        public boolean hasMember(String key) {
            return listener.canInvokeMember(key);
        }

        @Override
        public void putMember(String key, Value value) {
            throw new UnsupportedOperationException("The listener of a response is not written to");
        }
    }
}
