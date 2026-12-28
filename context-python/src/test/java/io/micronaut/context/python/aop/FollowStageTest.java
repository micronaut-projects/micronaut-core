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
package io.micronaut.context.python.aop;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FollowStageTest {

    @Test
    void theStageCompletesAfterTheArgumentsWereFollowed() throws Exception {
        List<String> order = new ArrayList<>();
        CompletableFuture<Object> operation = new CompletableFuture<>();
        CompletableFuture<Object> followed = PythonProxyCreator.followStage(operation, () -> order.add("follow"));
        followed.thenRun(() -> order.add("result"));

        operation.complete("done");

        assertEquals("done", followed.get(10, TimeUnit.SECONDS));
        assertEquals(List.of("follow", "result"), order);
    }

    @Test
    void aFailedRefreshFailsTheStage() {
        IllegalStateException refresh = new IllegalStateException("refresh");
        CompletableFuture<Object> operation = new CompletableFuture<>();
        CompletableFuture<Object> followed = PythonProxyCreator.followStage(operation, () -> {
            throw refresh;
        });

        operation.complete("done");

        assertTrue(followed.isDone());
        ExecutionException e = assertThrows(ExecutionException.class, () -> followed.get(10, TimeUnit.SECONDS));
        assertSame(refresh, e.getCause());
    }

    @Test
    void aFailedRefreshOfAFailedOperationKeepsTheFailureOfTheOperation() {
        IllegalStateException refresh = new IllegalStateException("refresh");
        IllegalArgumentException failure = new IllegalArgumentException("operation");
        CompletableFuture<Object> operation = new CompletableFuture<>();
        CompletableFuture<Object> followed = PythonProxyCreator.followStage(operation, () -> {
            throw refresh;
        });

        operation.completeExceptionally(failure);

        assertTrue(followed.isDone());
        ExecutionException e = assertThrows(ExecutionException.class, () -> followed.get(10, TimeUnit.SECONDS));
        assertSame(failure, e.getCause());
        assertArrayEquals(new Throwable[] {refresh}, failure.getSuppressed());
    }
}
