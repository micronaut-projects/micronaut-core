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
package io.micronaut.retry.intercept;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What the caller of a method with advice is given, which ends the call before it says that it is cancelled. An action
 * attached to the future would be too late for that: the ones its caller attached afterwards run first, and one that
 * leaves a bulkhead would let the call that is being cancelled into it.
 *
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Internal
final class CancellableResult extends CompletableFuture<Object> {
    private volatile boolean cancelling;
    private final AtomicReference<@Nullable Runnable> end = new AtomicReference<>();

    /**
     * @param end What ends the call when its caller cancels, set before the caller is given the result. It is kept only
     * until the result is complete: it refers to what the method returned, whose value can come later than the result
     */
    void endWith(Runnable end) {
        this.end.set(end);
        whenComplete((value, failure) -> this.end.set(null));
    }

    /**
     * @return Whether the caller cancels, which is so before the result is cancelled: nothing else completes it then
     */
    boolean isCancelling() {
        return cancelling;
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        if (!isDone()) {
            cancelling = true;
            Runnable action = end.get();
            if (action != null) {
                action.run();
            }
        }
        return super.cancel(mayInterruptIfRunning);
    }

    /**
     * Cancels what a method returned, where that can be cancelled: a stage that is no {@link CompletableFuture}, and
     * one that refuses, e.g. {@link CompletableFuture#minimalCompletionStage()}, goes on.
     *
     * @param stage What the method returned, or {@code null} where it did not return yet
     */
    static void cancel(@Nullable CompletionStage<?> stage) {
        if (stage instanceof CompletableFuture<?> future) {
            try {
                future.cancel(false);
            } catch (RuntimeException e) {
                // the call ends without it
            }
        }
    }
}
