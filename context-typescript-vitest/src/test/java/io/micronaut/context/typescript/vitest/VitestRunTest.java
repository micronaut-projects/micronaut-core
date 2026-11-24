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
package io.micronaut.context.typescript.vitest;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The results of the tests of a run, which the event loop gives and the thread of JUnit asks for, in either order.
 */
class VitestRunTest {

    private static final VitestReport.Test PASSED = new VitestReport.Test("passes", List.of(), "pass", 1, List.of());
    private static final VitestReport.Test SKIPPED = new VitestReport.Test("skipped", List.of(), "skip", 0, List.of());

    @Test
    void aResultAskedForAfterTheRunFailedIsTheFailure() throws Exception {
        VitestRun.Results results = new VitestRun.Results();
        IllegalStateException failure = new IllegalStateException("the run failed");
        // the loop fails the run once the tests are collected, before the thread of JUnit has asked for a result
        CountDownLatch collected = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        Thread loop = new Thread(() -> {
            try {
                collected.await();
            } catch (InterruptedException e) {
                return;
            }
            results.fail(failure);
            ended.countDown();
        });
        loop.start();
        collected.countDown();
        assertTrue(ended.await(10, TimeUnit.SECONDS));

        CompletableFuture<VitestReport.Test> result = results.of("late");

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
        assertSame(failure, thrown.getCause());
        loop.join();
    }

    @Test
    void aResultAskedForBeforeTheRunFailedIsTheFailure() {
        VitestRun.Results results = new VitestRun.Results();
        IllegalStateException failure = new IllegalStateException("the run failed");
        CompletableFuture<VitestReport.Test> result = results.of("early");

        results.fail(failure);

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
        assertSame(failure, thrown.getCause());
    }

    @Test
    void aResultIsWhatTheTestEndedWithOrWhatTheRunReportsOfIt() throws Exception {
        VitestRun.Results results = new VitestRun.Results();
        CompletableFuture<VitestReport.Test> early = results.of("skipped");
        results.of("ran").complete(PASSED);

        results.end(Map.of("ran", SKIPPED, "skipped", SKIPPED, "late", SKIPPED));

        // a test that ended keeps what it ended with, and one that did not run has what the report says of it,
        // whether it is asked for before the run ended or after
        assertSame(PASSED, results.of("ran").get(2, TimeUnit.SECONDS));
        assertSame(SKIPPED, early.get(2, TimeUnit.SECONDS));
        assertSame(SKIPPED, results.of("late").get(2, TimeUnit.SECONDS));
    }

    @Test
    void aTestTheRunEndedWithoutAResultForFails() {
        VitestRun.Results results = new VitestRun.Results();
        CompletableFuture<VitestReport.Test> early = results.of("early");

        results.end(Map.of());

        for (CompletableFuture<VitestReport.Test> result : List.of(early, results.of("late"))) {
            ExecutionException thrown = assertThrows(ExecutionException.class, () -> result.get(2, TimeUnit.SECONDS));
            assertEquals(IllegalStateException.class, thrown.getCause().getClass());
            assertTrue(thrown.getCause().getMessage().contains("without a result"), thrown.getCause().getMessage());
        }
    }
}
