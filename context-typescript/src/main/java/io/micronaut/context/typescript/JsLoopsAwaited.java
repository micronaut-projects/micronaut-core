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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * What a thread that is no event loop has loops do as Micronaut creates, refreshes or destroys a bean, and waits for.
 *
 * <p>Micronaut holds a lock then: that of the singleton it creates, of a dependent of it, or of the refreshable bean
 * it destroys. An event loop that asks for the same bean, as one does that serves a request, stops at the lock, and
 * comes to nothing it is handed. A thread that waited for it all the same would hold the lock for ever. So the wait
 * ends once a loop has stopped at a lock for a while: the loops then do what they were handed as they come to it,
 * which is before whatever they are handed next, and a failure is logged, as where a loop creates the bean.</p>
 *
 * <p>That a loop has stopped is seen from outside: its thread waits, and it has not answered what it was asked
 * meanwhile. A loop that has something else to do is not taken for one that has stopped, however long that lasts, nor
 * is one that awaits a promise.</p>
 */
@Internal
final class JsLoopsAwaited {

    private static final Logger LOG = LoggerFactory.getLogger(JsLoopsAwaited.class);
    private static final long SAMPLE_MILLIS = 10;
    // how many samples in a row find a loop stopped before the wait ends: other locks are held for a moment
    private static final int STOPPED_SAMPLES = 10;

    private final List<CompletableFuture<?>> handed = new ArrayList<>();
    private final Map<JsEventLoop, Watched> watched = new LinkedHashMap<>();

    /**
     * @param group The loops: one that was handed something may wait for any of them
     */
    @SuppressWarnings("resource") // the loops are the run time's, which closes them
    JsLoopsAwaited(JsEventLoopGroup group) {
        group.loops().forEach(loop -> watched.put(loop, new Watched(loop)));
    }

    /**
     * Hands a loop something to do.
     *
     * @param loop The loop
     * @param task Does it, and gives what ends when all of it is done
     */
    void hand(JsEventLoop loop, Supplier<CompletableFuture<?>> task) {
        watched.computeIfAbsent(loop, Watched::new);
        handed.add(loop.<CompletableFuture<?>>submit(task).thenCompose(done -> done));
    }

    /**
     * Waits until the loops have done what they were handed, or one of them has stopped at a lock.
     *
     * @param bean The bean, for what is logged of a failure that comes later
     * @param what What the loops were handed
     * @throws CompletionException If one of them failed
     */
    void await(JsBean bean, String what) {
        if (!await()) {
            LOG.debug("Not waiting for [{}] of [{}]: an event loop waits for a lock, which may be the one held here", what, bean.exportName);
            report(bean, what);
        }
    }

    /**
     * Has a failure of what the loops were handed logged, where nobody waits for them.
     *
     * @param bean The bean
     * @param what What the loops were handed
     */
    void report(JsBean bean, String what) {
        handed.forEach(later -> JsBeanLifecycle.reportLater(bean, what, later));
    }

    /**
     * Waits until the loops have done what they were handed, or one of them has stopped at a lock.
     *
     * @return Whether they have done it
     * @throws CompletionException If one of them failed
     */
    boolean await() {
        CompletableFuture<@Nullable Void> all = CompletableFuture.allOf(handed.toArray(CompletableFuture[]::new));
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    all.get(SAMPLE_MILLIS, TimeUnit.MILLISECONDS);
                    return true;
                } catch (TimeoutException e) {
                    if (anyStopped()) {
                        return false;
                    }
                } catch (ExecutionException e) {
                    throw new CompletionException(e.getCause());
                } catch (InterruptedException e) {
                    // what the bean needs is done all the same, and the thread is told once it is
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean anyStopped() {
        boolean stopped = false;
        for (Watched loop : watched.values()) {
            // each is asked in every sample
            stopped |= loop.stopped();
        }
        return stopped;
    }

    /**
     * A loop that is asked again and again whether it comes to what it is handed. Used by the thread that waits, and
     * answered by the loop.
     */
    private static final class Watched {

        private final JsEventLoop loop;
        private volatile boolean answered = true;
        private int samples;

        private Watched(JsEventLoop loop) {
            this.loop = loop;
        }

        private boolean stopped() {
            if (answered) {
                samples = 0;
                answered = false;
                try {
                    loop.execute(() -> answered = true);
                } catch (RejectedExecutionException e) {
                    // the loop has closed: it answers nothing, and nothing waits for it
                    answered = true;
                }
                return false;
            }
            samples = loop.isStopped() ? samples + 1 : 0;
            return samples >= STOPPED_SAMPLES;
        }
    }
}
