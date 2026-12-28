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

import io.micronaut.inject.qualifiers.Qualifiers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrentRegisterSingletonTest {

    private static final int THREADS = 8;
    private static final int PER_THREAD = 25;
    private static final int ROUNDS = 4;

    @Test
    void concurrentRegistrationKeepsEveryBean() throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                registerFromManyThreads(executor);
            }
        } finally {
            executor.shutdownNow();
        }
        assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS), "Executor did not terminate");
    }

    private void registerFromManyThreads(ExecutorService executor) throws InterruptedException {
        List<Throwable> failures = new CopyOnWriteArrayList<>();
        try (BeanContext context = BeanContext.run()) {
            AtomicInteger ids = new AtomicInteger();
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(THREADS);
            for (int thread = 0; thread < THREADS; thread++) {
                executor.execute(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < PER_THREAD; i++) {
                            int id = ids.getAndIncrement();
                            // each registration stands alone, so one failure does not abandon the rest
                            // of this thread's beans and hide them from the assertions below
                            try {
                                context.registerSingleton(String.class, "bean" + id, Qualifiers.byName("n" + id));
                            } catch (RuntimeException e) {
                                failures.add(e);
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failures.add(e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(60, TimeUnit.SECONDS), "Registration did not finish");

            assertEquals(List.of(), failures, () -> "Registration threw " + failures.size() + " time(s), first: " + failures.get(0));
            assertEquals(THREADS * PER_THREAD, ids.get(), "Not every registration was attempted");
            for (int id = 0; id < THREADS * PER_THREAD; id++) {
                String name = "n" + id;
                assertEquals("bean" + id, context.getBean(String.class, Qualifiers.byName(name)), () -> "Bean " + name + " was lost");
            }
        }
    }
}
