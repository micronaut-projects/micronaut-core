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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.BeanContextException;
import io.micronaut.context.scope.BeanCreationContext;
import io.micronaut.context.scope.CreatedBean;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanIdentifier;
import io.micronaut.runtime.context.scope.Refreshable;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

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
    void concurrentFirstCallsCreateBeanOnce() throws Exception {
        var refreshScope = new RefreshScope(null);
        var id = new StubBeanIdentifier("A", 42);
        var creations = new AtomicInteger();
        var context = new StubBeanCreationContext<>(id, "beanA") {
            @Override
            public CreatedBean<String> create() {
                creations.incrementAndGet();
                try {
                    // widen the race window so concurrent callers overlap
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return super.create();
            }
        };

        int threads = 16;
        var start = new CountDownLatch(1);
        var executor = newDaemonExecutor(threads);
        try {
            var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return refreshScope.getOrCreate(context);
                }));
            }
            start.countDown();
            for (Future<String> future : futures) {
                // timed get on the test thread: a worker failure or a hang
                // fails the test instead of being discarded with the Future
                assertEquals("beanA", future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            shutdownBounded(executor);
        }
        assertEquals(1, creations.get());
    }

    @Test
    void concurrentNestedCreationCycleFailsInsteadOfDeadlocking() throws Exception {
        var refreshScope = new RefreshScope(null);
        var idA = new StubBeanIdentifier("A", 1);
        var idB = new StubBeanIdentifier("B", 2);
        var bothCreating = new CountDownLatch(2);
        // Each bean's creation resolves the other bean, on separate threads:
        // one side must fail with a bean creation error rather than both
        // threads waiting on each other forever.
        var contextA = new StubBeanCreationContext<>(idA, "beanA") {
            @Override
            public CreatedBean<String> create() {
                await(bothCreating);
                refreshScope.getOrCreate(new StubBeanCreationContext<>(idB, "beanB"));
                return super.create();
            }
        };
        var contextB = new StubBeanCreationContext<>(idB, "beanB") {
            @Override
            public CreatedBean<String> create() {
                await(bothCreating);
                refreshScope.getOrCreate(new StubBeanCreationContext<>(idA, "beanA"));
                return super.create();
            }
        };

        var executor = newDaemonExecutor(2);
        try {
            Future<String> futureA = executor.submit(() -> refreshScope.getOrCreate(contextA));
            Future<String> futureB = executor.submit(() -> refreshScope.getOrCreate(contextB));
            int succeeded = 0;
            int failed = 0;
            for (Future<String> future : java.util.List.of(futureA, futureB)) {
                try {
                    future.get(30, TimeUnit.SECONDS);
                    succeeded++;
                } catch (ExecutionException e) {
                    assertTrue(e.getCause() instanceof BeanContextException, String.valueOf(e.getCause()));
                    failed++;
                }
            }
            assertEquals(1, succeeded);
            assertEquals(1, failed);
        } finally {
            shutdownBounded(executor);
        }
    }

    // State shared with the cross-scope beans below, reset by the test before the context starts.
    private static final AtomicReference<CountDownLatch> singletonCreating = new AtomicReference<>(new CountDownLatch(1));
    private static final AtomicReference<Thread> refreshCreatorThread = new AtomicReference<>();
    private static final AtomicBoolean singletonDanceDone = new AtomicBoolean();

    @Test
    void crossScopeCreationCycleFailsInsteadOfDeadlocking() throws Exception {
        // Mixed scopes through a real BeanContext: one worker creates the @Refreshable bean, whose
        // @PostConstruct resolves a singleton another worker is initializing, so it blocks on the
        // singleton scope's monitor; the initializing worker's @PostConstruct then calls the
        // refreshable proxy. That second wait would close a cycle across scopes and must fail with
        // a bean creation error instead of both workers deadlocking. The refreshable creation then
        // completes by creating the singleton itself once the failed attempt releases the monitor.
        singletonCreating.set(new CountDownLatch(1));
        refreshCreatorThread.set(null);
        singletonDanceDone.set(false);
        try (ApplicationContext context = ApplicationContext.run(Map.of("spec.name", "RefreshScopeGetOrCreateTest"))) {
            var executor = newDaemonExecutor(2);
            try {
                Future<String> refreshFuture = executor.submit(() -> {
                    refreshCreatorThread.set(Thread.currentThread());
                    return context.getBean(CrossScopeRefreshable.class).ping();
                });
                Future<CrossScopeSingleton> singletonFuture = executor.submit(() -> context.getBean(CrossScopeSingleton.class));
                try {
                    singletonFuture.get(30, TimeUnit.SECONDS);
                    fail("expected the cross-scope wait to fail instead of deadlocking");
                } catch (ExecutionException e) {
                    // The failure must be the cycle detection itself, not this fixture's own
                    // setup timeouts, which also surface as BeanContextException.
                    assertTrue(hasCauseMessageContaining(e, "Circular @Refreshable bean creation"),
                        String.valueOf(e.getCause()));
                }
                assertEquals("pong", refreshFuture.get(30, TimeUnit.SECONDS));
            } finally {
                shutdownBounded(executor);
            }
        }
    }

    private static boolean hasCauseMessageContaining(Throwable throwable, String fragment) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBlockedOnSingletonScope(Thread thread) {
        var info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
        if (info == null || info.getThreadState() != Thread.State.BLOCKED
            || info.getLockOwnerId() != Thread.currentThread().getId()) {
            return false;
        }
        for (StackTraceElement frame : thread.getStackTrace()) {
            if (frame.getClassName().equals("io.micronaut.context.SingletonScope")
                && frame.getMethodName().equals("getOrCreate")) {
                return true;
            }
        }
        return false;
    }

    @Singleton
    @Requires(property = "spec.name", value = "RefreshScopeGetOrCreateTest")
    public static class CrossScopeSingleton {

        private final BeanContext beanContext;

        CrossScopeSingleton(BeanContext beanContext) {
            this.beanContext = beanContext;
        }

        @PostConstruct
        void init() throws InterruptedException {
            if (!singletonDanceDone.compareAndSet(false, true)) {
                // The refreshable creator retries this singleton after the first attempt fails;
                // that creation must simply succeed.
                return;
            }
            singletonCreating.get().countDown();
            // Wait until the refreshable creator is blocked on this singleton's monitor. A bare
            // BLOCKED state could be any monitor acquired during bean lookup, so require the
            // blocked frame to be inside SingletonScope.getOrCreate with this thread as the
            // monitor owner: only then is its wait recorded in the shared graph and the cycle
            // check on the refreshable wait below guaranteed to see the edge back to this thread.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            Thread refreshCreator;
            while ((refreshCreator = refreshCreatorThread.get()) == null
                || !isBlockedOnSingletonScope(refreshCreator)) {
                if (System.nanoTime() > deadline) {
                    throw new BeanContextException("timed out waiting for the refreshable creator to block on this singleton");
                }
                Thread.sleep(5);
            }
            beanContext.getBean(CrossScopeRefreshable.class).ping();
        }
    }

    @Refreshable
    @Requires(property = "spec.name", value = "RefreshScopeGetOrCreateTest")
    public static class CrossScopeRefreshable {

        private final BeanContext beanContext;

        CrossScopeRefreshable(BeanContext beanContext) {
            this.beanContext = beanContext;
        }

        @PostConstruct
        void init() throws InterruptedException {
            if (!singletonCreating.get().await(30, TimeUnit.SECONDS)) {
                throw new BeanContextException("timed out waiting for the singleton creation to start");
            }
            beanContext.getBean(CrossScopeSingleton.class);
        }

        public String ping() {
            return "pong";
        }
    }

    // Daemon workers with bounded cleanup: if a worker ever deadlocks, the
    // timed Future.get above fails the test and neither ExecutorService.close()
    // nor JVM shutdown waits indefinitely for the stuck workers.
    private static ExecutorService newDaemonExecutor(int threads) {
        return Executors.newFixedThreadPool(threads, runnable -> {
            var thread = new Thread(runnable);
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void shutdownBounded(ExecutorService executor) throws InterruptedException {
        executor.shutdownNow();
        executor.awaitTermination(5, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        latch.countDown();
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                fail("timed out waiting for the concurrent creation to start");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(e);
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
