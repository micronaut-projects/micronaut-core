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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A publisher is cancelled exactly once, whether or not the executor of the route runs the cancellation in time.
 */
@Timeout(30)
class RouteExecutorCancellationTest {
    private static final String FALLBACK_THREAD = "route-cancellation";
    private static final int LONGER_THAN_THE_FALLBACK_DELAY_MILLIS = 1500;

    private final BlockingQueue<String> cancellations = new LinkedBlockingQueue<>();

    @Test
    void theExecutorCancelsAndTheFallbackDoesNothing() throws InterruptedException {
        BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        cancel(tasks::add);

        tasks.poll(10, TimeUnit.SECONDS).run();
        assertEquals(Thread.currentThread().getName(), cancellations.poll());
        assertNull(cancellations.poll(LONGER_THAN_THE_FALLBACK_DELAY_MILLIS, TimeUnit.MILLISECONDS));
    }

    @Test
    void theFallbackCancelsWhenTheExecutorRejects() throws InterruptedException {
        cancel(command -> {
            throw new RejectedExecutionException("full");
        });

        assertEquals(FALLBACK_THREAD, cancellations.poll(10, TimeUnit.SECONDS));
        assertNull(cancellations.poll(LONGER_THAN_THE_FALLBACK_DELAY_MILLIS, TimeUnit.MILLISECONDS));
    }

    @Test
    void theFallbackCancelsWhenTheTaskStaysQueuedAndTheLateTaskDoesNothing() throws InterruptedException {
        BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        cancel(tasks::add);

        assertEquals(FALLBACK_THREAD, cancellations.poll(10, TimeUnit.SECONDS));
        tasks.poll(10, TimeUnit.SECONDS).run();
        assertTrue(cancellations.isEmpty());
    }

    @Test
    void theFallbackCancelsWhileTheSubmissionToTheExecutorBlocks() throws InterruptedException {
        CountDownLatch space = new CountDownLatch(1);
        BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        // like a rejection handler that waits for space in the queue; this would never return if it blocked the caller
        cancel(command -> {
            try {
                space.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            tasks.add(command);
        });

        assertEquals(FALLBACK_THREAD, cancellations.poll(10, TimeUnit.SECONDS));
        space.countDown();
        tasks.poll(10, TimeUnit.SECONDS).run();
        assertTrue(cancellations.isEmpty());
    }

    private void cancel(Executor executor) {
        BaseSubscriber<Object> subscriber = new BaseSubscriber<>() {
            @Override
            protected void hookOnSubscribe(Subscription subscription) {
                subscription.request(1);
            }
        };
        Flux.never()
            .doOnCancel(() -> cancellations.add(Thread.currentThread().getName()))
            .cancelOn(Schedulers.fromExecutor(command -> RouteExecutor.executeCancellation(executor, command)))
            .subscribe(subscriber);
        subscriber.cancel();
    }
}
