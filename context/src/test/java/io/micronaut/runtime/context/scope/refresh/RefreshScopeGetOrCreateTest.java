/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.runtime.context.scope.refresh;

import io.micronaut.context.scope.BeanCreationContext;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanIdentifier;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic unit test for {@link RefreshScope#getOrCreate(BeanCreationContext)}.
 * <p>
 * Verifies that nested {@code getOrCreate()} calls do not throw
 * {@code IllegalStateException: Recursive update}, which was previously caused
 * by {@code ConcurrentHashMap.computeIfAbsent()} when two {@link BeanIdentifier}
 * keys hashed to the same bucket.
 */
class RefreshScopeGetOrCreateTest {

    @Test
    void nestedGetOrCreateWithCollidingHashCodesDoesNotThrow() {
        var refreshScope = new RefreshScope(null);

        // Force both identifiers to the same hashCode to guarantee a bucket collision
        var idB = new StubBeanIdentifier("B", 42);
        var contextB = new StubBeanCreationContext<>(idB, "beanB");

        var idA = new StubBeanIdentifier("A", 42);
        // contextA's create() triggers a nested getOrCreate() for contextB,
        // simulating a @Refreshable bean whose @PostConstruct resolves
        // another @Refreshable dependency.
        var contextA = new StubBeanCreationContext<>(idA, "beanA") {
            @Override
            public CreatedBean<String> create() {
                refreshScope.getOrCreate(contextB);
                return super.create();
            }
        };

        String resultA = assertDoesNotThrow(() -> refreshScope.getOrCreate(contextA));
        assertEquals("beanA", resultA);
        assertEquals("beanB", refreshScope.getOrCreate(contextB));
    }

    @Test
    void concurrentFirstCallsCreateOneTarget() throws Exception {
        var refreshScope = new RefreshScope(null);
        var id = new StubBeanIdentifier("A", 42);
        var creations = new AtomicInteger();
        var creationEntered = new CountDownLatch(1);
        var releaseCreation = new CountDownLatch(1);
        var context = new StubBeanCreationContext<>(id, "beanA") {
            @Override
            public CreatedBean<String> create() {
                creations.incrementAndGet();
                creationEntered.countDown();
                try {
                    if (!releaseCreation.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("creation was not released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return super.create();
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = executor.submit(() -> refreshScope.getOrCreate(context));
            assertTrue(creationEntered.await(30, TimeUnit.SECONDS));
            var secondState = new AtomicReference<Thread>();
            Future<String> second = executor.submit(() -> {
                secondState.set(Thread.currentThread());
                return refreshScope.getOrCreate(context);
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            boolean secondWaiting = false;
            while (System.nanoTime() < deadline) {
                Thread thread = secondState.get();
                if (thread != null && (thread.getState() == Thread.State.BLOCKED
                        || thread.getState() == Thread.State.TIMED_WAITING)) {
                    secondWaiting = true;
                    break;
                }
                Thread.sleep(1);
            }
            assertTrue(secondWaiting);
            releaseCreation.countDown();
            assertEquals("beanA", first.get(30, TimeUnit.SECONDS));
            assertEquals("beanA", second.get(30, TimeUnit.SECONDS));
        } finally {
            releaseCreation.countDown();
            executor.shutdownNow();
        }
        assertEquals(1, creations.get());
    }

    @Test
    void concurrentNestedCreationCycleFailsInsteadOfDeadlocking() throws Exception {
        var refreshScope = new RefreshScope(null);
        var idA = new StubBeanIdentifier("A", 42);
        var idB = new StubBeanIdentifier("B", 43);
        var enteredA = new CountDownLatch(1);
        var enteredB = new CountDownLatch(1);
        var contextB = new StubBeanCreationContext<>(idB, "beanB") {
            @Override
            public CreatedBean<String> create() {
                enteredB.countDown();
                await(enteredA);
                refreshScope.getOrCreate(new StubBeanCreationContext<>(idA, "beanA"));
                return super.create();
            }
        };
        var contextA = new StubBeanCreationContext<>(idA, "beanA") {
            @Override
            public CreatedBean<String> create() {
                enteredA.countDown();
                await(enteredB);
                refreshScope.getOrCreate(contextB);
                return super.create();
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = executor.submit(() -> refreshScope.getOrCreate(contextA));
            Future<String> second = executor.submit(() -> refreshScope.getOrCreate(contextB));
            int failures = 0;
            for (Future<String> result : List.of(first, second)) {
                try {
                    result.get(30, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    failures++;
                    assertTrue(e.getCause() instanceof IllegalStateException);
                    assertTrue(e.getCause().getMessage().contains("Circular"));
                }
            }
            assertTrue(failures >= 1);
        } finally {
            executor.shutdownNow();
        }
        assertEquals("beanA", refreshScope.getOrCreate(new StubBeanCreationContext<>(idA, "beanA")));
        assertEquals("beanB", refreshScope.getOrCreate(new StubBeanCreationContext<>(idB, "beanB")));
    }

    @Test
    void failedAndRemovedCreationsCanBeRetried() {
        var refreshScope = new RefreshScope(null);
        var id = new StubBeanIdentifier("A", 42);
        var attempts = new AtomicInteger();
        var context = new StubBeanCreationContext<>(id, "beanA") {
            @Override
            public CreatedBean<String> create() {
                if (attempts.incrementAndGet() == 1) {
                    throw new IllegalStateException("creation failed");
                }
                return super.create();
            }
        };
        assertThrows(IllegalStateException.class, () -> refreshScope.getOrCreate(context));
        assertEquals("beanA", refreshScope.getOrCreate(context));
        assertEquals("beanA", refreshScope.remove(id).orElseThrow());
        assertEquals("beanA", refreshScope.getOrCreate(context));
        assertEquals(3, attempts.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("nested creation was not entered");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * A {@link BeanIdentifier} with a controllable {@code hashCode()},
     * allowing forced bucket collisions in {@code ConcurrentHashMap}.
     */
    static class StubBeanIdentifier implements BeanIdentifier {
        private final String name;
        private final int hash;

        StubBeanIdentifier(String name, int hash) {
            this.name = name;
            this.hash = hash;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public int length() {
            return name.length();
        }

        @Override
        public char charAt(int index) {
            return name.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return name.subSequence(start, end);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof StubBeanIdentifier that)) {
                return false;
            }
            return name.equals(that.name);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    static class StubBeanCreationContext<T> implements BeanCreationContext<T> {
        private final BeanIdentifier id;
        private final T bean;

        StubBeanCreationContext(BeanIdentifier id, T bean) {
            this.id = id;
            this.bean = bean;
        }

        @Override
        public BeanDefinition<T> definition() {
            return null;
        }

        @Override
        public BeanIdentifier id() {
            return id;
        }

        @Override
        public CreatedBean<T> create() {
            return new StubCreatedBean<>(id, bean);
        }
    }

    static class StubCreatedBean<T> implements CreatedBean<T> {
        private final BeanIdentifier id;
        private final T bean;

        StubCreatedBean(BeanIdentifier id, T bean) {
            this.id = id;
            this.bean = bean;
        }

        @Override
        public BeanDefinition<T> definition() {
            return null;
        }

        @Override
        public T bean() {
            return bean;
        }

        @Override
        public BeanIdentifier id() {
            return id;
        }

        @Override
        public void close() {
            // no-op
        }
    }
}
