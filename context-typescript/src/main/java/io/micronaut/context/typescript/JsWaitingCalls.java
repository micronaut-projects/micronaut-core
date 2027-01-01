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
import org.graalvm.polyglot.PolyglotException;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The calls of Java that wait for a promise of an event loop, and what becomes of them where the engine fails.
 *
 * <p>An error inside the engine is none that JavaScript can catch: no {@code catch} and no {@code finally} of the
 * function it ends is run, and the promise of the function is never settled. Whoever waits for it would wait for ever,
 * and a context the function brought back would stay on the thread of the loop. The engine also drops the promise jobs
 * that were to run after it, and the functions they would have gone on with wait for ever too. The loop lets go of the
 * context, and fails the calls that nothing can settle any more. The engine names no function, so these are:</p>
 *
 * <ul>
 *     <li>the calls with the propagated context the function ran with, as those of one request;</li>
 *     <li>any other call that waited as the engine failed, once the loop awaits nothing but promises and has no timer:
 *     until then something may still settle the promise.</li>
 * </ul>
 *
 * <p>Used on the thread of the loop alone.</p>
 */
@Internal
final class JsWaitingCalls {

    private final JsEventLoop loop;
    // the contexts that functions brought back and have not let go of, the last one first
    private final Deque<Bound> bound = new ArrayDeque<>();
    private @Nullable Call first;
    private int count;
    // how many of them waited as the engine failed
    private int doubtful;

    /**
     * @param loop The loop
     */
    JsWaitingCalls(JsEventLoop loop) {
        this.loop = loop;
    }

    /**
     * Says that a call waits for a promise.
     *
     * @param call The call, which waits for nothing yet
     */
    void add(Call call) {
        Call next = first;
        call.next = next;
        if (next != null) {
            next.previous = call;
        }
        first = call;
        call.waits = true;
        count++;
    }

    /**
     * Says that a call waits no more. It may be said more than once.
     *
     * @param call The call
     */
    void remove(Call call) {
        if (!call.waits) {
            return;
        }
        Call previous = call.previous;
        Call next = call.next;
        if (previous == null) {
            first = next;
        } else {
            previous.next = next;
        }
        if (next != null) {
            next.previous = previous;
        }
        call.previous = null;
        call.next = null;
        call.waits = false;
        count--;
        if (call.failure != null) {
            call.failure = null;
            doubtful--;
        }
    }

    /**
     * Notes the context a function brought back.
     *
     * @param context The context
     * @param scope What lets go of it
     * @return What the function calls to let go of it
     */
    Runnable bound(@Nullable PropagatedContext context, PropagatedContext.Scope scope) {
        Bound entry = new Bound(context, scope);
        bound.push(entry);
        return () -> {
            // the last one but for a function that failed as it let go of its own
            bound.remove(entry);
            scope.close();
        };
    }

    /**
     * @return How many contexts are bound, for a task that begins. One that runs while another waits for a loop
     *     begins with those of the other.
     */
    int bound() {
        return bound.size();
    }

    /**
     * Tells what a task of the loop failed with, once it has left JavaScript.
     *
     * @param failure The failure
     * @param context The propagated context of the task, or {@code null} for none
     * @param before What {@link #bound()} answered as the task began
     */
    void failed(Throwable failure, @Nullable PropagatedContext context, int before) {
        if (!(failure instanceof PolyglotException exception) || !exception.isInternalError()) {
            return;
        }
        // the function that was ended had the context it brought back last, or that of the task
        PropagatedContext ended = context;
        if (bound.size() > before) {
            ended = bound.element().context;
            while (bound.size() > before) {
                bound.pop().scope.close();
            }
        }
        List<Call> stranded = new ArrayList<>();
        for (Call call = first; call != null; call = call.next) {
            if (call.failure == null) {
                call.failure = failure;
                doubtful++;
            }
            if (ended != null && call.context == ended) {
                stranded.add(call);
            }
        }
        stranded.forEach(this::strand);
    }

    /**
     * Looks for calls that nothing can settle any more, as a task of the loop has ended.
     */
    void taskEnded() {
        if (nothingSettles()) {
            // behind what the loop has queued, which may settle one of them
            loop.queueUnlessClosed(() -> {
                if (nothingSettles()) {
                    List<Call> stranded = new ArrayList<>();
                    for (Call call = first; call != null; call = call.next) {
                        if (call.failure != null) {
                            stranded.add(call);
                        }
                    }
                    stranded.forEach(this::strand);
                }
            });
        }
    }

    private boolean nothingSettles() {
        return doubtful > 0 && loop.awaitsNothingBut(count);
    }

    private void strand(Call call) {
        Throwable failure = call.failure;
        remove(call);
        call.failed(new IllegalStateException("The JavaScript engine failed while this call waited for a promise, which nothing settles any more", failure));
    }

    /**
     * A call that waits for a promise.
     */
    abstract static class Call {

        private final @Nullable PropagatedContext context;
        private @Nullable Call previous;
        private @Nullable Call next;
        private boolean waits;
        // what the engine failed with while it waited
        private @Nullable Throwable failure;

        /**
         * @param context The propagated context of the call, or {@code null} for none
         */
        Call(@Nullable PropagatedContext context) {
            this.context = context;
        }

        /**
         * Ends the call, which waits no more. It is told on the thread of the loop.
         *
         * @param failure The failure
         */
        abstract void failed(Throwable failure);
    }

    private record Bound(@Nullable PropagatedContext context, PropagatedContext.Scope scope) {
    }
}
