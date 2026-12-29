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
package io.micronaut.http.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A publisher is cancelled exactly once, whichever of the executor of the route and the fallback scheduler accept it.
 */
class RouteExecutorCancellationTest {
    private static final Executor REJECTING_EXECUTOR = command -> {
        throw new RejectedExecutionException("full");
    };
    /**
     * Rejects delayed tasks, like the bounded elastic scheduler when its queue is full.
     */
    private static final Scheduler REJECTING_FALLBACK = Schedulers.immediate();

    private final Scheduler fallback = Schedulers.newSingle("fallback");
    private final BlockingQueue<String> cancellations = new LinkedBlockingQueue<>();

    @AfterEach
    void dispose() {
        fallback.dispose();
    }

    @Test
    void theExecutorCancelsWhenTheFallbackRejects() {
        Queue<Runnable> tasks = new ArrayDeque<>();
        cancel(tasks::add, REJECTING_FALLBACK);

        assertEquals(1, tasks.size());
        assertTrue(cancellations.isEmpty());
        tasks.remove().run();
        assertEquals(1, cancellations.size());
    }

    @Test
    void theFallbackCancelsWhenTheExecutorRejects() throws InterruptedException {
        cancel(REJECTING_EXECUTOR, fallback);

        assertCancelledOnceOnFallback();
    }

    @Test
    void theFallbackCancelsWhenTheExecutorIsLateAndTheLateTaskDoesNothing() throws InterruptedException {
        Queue<Runnable> tasks = new ArrayDeque<>();
        cancel(tasks::add, fallback);

        assertCancelledOnceOnFallback();
        tasks.remove().run();
        assertTrue(cancellations.isEmpty());
    }

    @Test
    void theCallerCancelsWhenBothReject() {
        cancel(REJECTING_EXECUTOR, REJECTING_FALLBACK);

        assertEquals(Thread.currentThread().getName(), cancellations.poll());
        assertTrue(cancellations.isEmpty());
    }

    private void assertCancelledOnceOnFallback() throws InterruptedException {
        String thread = cancellations.poll(10, TimeUnit.SECONDS);
        assertNotNull(thread);
        assertTrue(thread.startsWith("fallback"), thread);
        assertNull(cancellations.poll(100, TimeUnit.MILLISECONDS));
    }

    private void cancel(Executor executor, Scheduler fallback) {
        BaseSubscriber<Object> subscriber = new BaseSubscriber<>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                subscription.request(1);
            }
        };
        Flux.never()
            .doOnCancel(() -> cancellations.add(Thread.currentThread().getName()))
            .cancelOn(Schedulers.fromExecutor(command -> RouteExecutor.executeCancellation(executor, fallback, command)))
            .subscribe(subscriber);
        subscriber.cancel();
    }
}
