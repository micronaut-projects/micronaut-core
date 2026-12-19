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
package io.micronaut.context;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

/**
 * Runs a synchronous call into the context without blocking its caller, for {@link BeanContext#getBeanAsync},
 * {@link LifeCycle#startAsync} and the like.
 *
 * <p>The call runs as it is, on a virtual thread: a lookup creates the bean, and the beans it depends on, as the
 * synchronous lookup would, in the same order, with the same visibility and the same failures; starting or stopping
 * a context runs the same callbacks in the same order. Waiting for a lifecycle method that completes asynchronously
 * parks the virtual thread, which releases the platform thread that carried it, so the caller and the platform
 * threads remain free meanwhile.</p>
 *
 * @author Matthew de Detrich
 * @since 5.4.0
 */
@Internal
final class VirtualThreadCall {

    /**
     * The factory of the virtual threads: unlike their builder, it is safe to use concurrently.
     */
    private static final ThreadFactory THREADS = Thread.ofVirtual().name("micronaut-context-call-", 0).factory();

    private VirtualThreadCall() {
    }

    /**
     * Runs a call on a virtual thread, in the propagated context of the caller.
     *
     * @param call The call
     * @param <T>  The result type
     * @return The stage that completes with what the call returns, or with what it throws
     */
    static <T> CompletionStage<T> run(Supplier<T> call) {
        CompletableFuture<T> result = new CompletableFuture<>();
        // the propagated context is entered and left inside the try: a failure to do either completes the stage too
        Supplier<T> inContext = PropagatedContext.wrapCurrent(call);
        try {
            THREADS.newThread(() -> {
                try {
                    result.complete(inContext.get());
                } catch (Throwable e) {
                    result.completeExceptionally(e);
                }
            }).start();
        } catch (Throwable e) {
            // the thread could not start
            result.completeExceptionally(e);
        }
        return result;
    }
}
