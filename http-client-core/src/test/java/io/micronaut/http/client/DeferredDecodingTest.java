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
package io.micronaut.http.client;

import io.micronaut.http.body.BodyElements;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The elements a filter replaces the received ones with.
 */
class DeferredDecodingTest {

    private final AtomicInteger released = new AtomicInteger();

    private <E> BodyElements<E> replaced(BodyElements<E> replacement) {
        return new DeferredDecoding.ElementsType<E>().releasing(replacement, released::incrementAndGet);
    }

    @Test
    void closingAfterTheEndFails() {
        try (BodyElements<String> elements = replaced(() -> CompletableFuture.completedStage(Optional.empty()))) {
            readToTheEnd(elements);
            elements.close();
            assertClosed(elements);
        }
    }

    @Test
    void closingAsynchronouslyAfterTheEndFails() {
        try (BodyElements<String> elements = replaced(() -> CompletableFuture.completedStage(Optional.empty()))) {
            readToTheEnd(elements);
            elements.closeAsync().toCompletableFuture().join();
            assertClosed(elements);
        }
    }

    private void readToTheEnd(BodyElements<String> elements) {
        assertTrue(elements.next().toCompletableFuture().join().isEmpty());
        assertEquals(1, released.get());
        assertEquals(BodyElements.State.COMPLETED, elements.state());
        assertNull(elements.failure());
    }

    private static void assertClosed(BodyElements<String> elements) {
        assertEquals(BodyElements.State.FAILED, elements.state());
        assertInstanceOf(CancellationException.class, elements.failure());
        assertThrows(IllegalStateException.class, elements::next);
    }

    @Test
    void anElementNobodyTakesIsClosed() {
        CompletableFuture<Optional<AutoCloseable>> pending = new CompletableFuture<>();
        AtomicBoolean closed = new AtomicBoolean();
        try (BodyElements<AutoCloseable> elements = replaced(() -> pending)) {
            assertTrue(elements.next().toCompletableFuture().cancel(false));
            pending.complete(Optional.of(() -> closed.set(true)));

            assertTrue(closed.get());
        }
    }

    @Test
    void cancellingTheCloseDoesNotKeepTheReceivedBody() {
        CompletableFuture<Void> cleanup = new CompletableFuture<>();
        try (BodyElements<String> elements = replaced(new BodyElements<>() {
            @Override
            public CompletionStage<Optional<String>> next() {
                return CompletableFuture.completedStage(Optional.of("a"));
            }

            @Override
            public CompletionStage<Void> closeAsync() {
                return cleanup;
            }
        })) {
            CompletionStage<Void> closing = elements.closeAsync();
            closing.toCompletableFuture().cancel(false);
            assertSame(closing, elements.closeAsync());
            assertFalse(cleanup.isDone());
            assertEquals(0, released.get());

            cleanup.complete(null);
            assertEquals(1, released.get());
            assertFalse(closing.toCompletableFuture().isCompletedExceptionally());
        }
    }

    @Test
    void aFailureReleasesTheReceivedBody() {
        IllegalArgumentException failure = new IllegalArgumentException("failed");
        try (BodyElements<String> elements = replaced(() -> CompletableFuture.failedStage(failure))) {
            assertTrue(elements.next().toCompletableFuture().isCompletedExceptionally());
            assertEquals(1, released.get());
            assertEquals(BodyElements.State.FAILED, elements.state());
            assertSame(failure, elements.failure());
        }
    }
}
