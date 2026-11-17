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

import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A method marked to run on an executor runs in a worker context: the thread of the executor that calls it enters a
 * context of its own kind and runs the JavaScript there, where it may block, while the event loops go on serving.
 */
class JsWorkersTest {

    private static final int LOOPS = 2;
    private static final int WORKERS = 3;
    private static final Object[] NONE = new Object[0];
    private static final String MODULE = "/app/reports.js";
    private static final String SOURCE = """
        const Thread = Java.type('java.lang.Thread');
        export class Reports {
            constructor(gauge) {
                this.gauge = gauge;
                this.calls = 0;
            }
            // blocks the thread it runs on, as a call that reads a file or waits for a database does
            slow(millis) {
                this.gauge.entered();
                try {
                    Thread.sleep(millis);
                } finally {
                    this.gauge.left();
                }
                return Thread.currentThread().getName();
            }
            where() {
                return Thread.currentThread().getName();
            }
            count() {
                return ++this.calls;
            }
            reset() {
                this.calls = 100;
            }
            async later(stage) {
                const before = Thread.currentThread().getName();
                const value = await stage;
                return before + '|' + Thread.currentThread().getName() + '|' + value;
            }
            async timed() {
                await new Promise((resolve) => setTimeout(resolve, 20));
                return Thread.currentThread().getName();
            }
            async *items() {
                yield Thread.currentThread().getName();
                yield Thread.currentThread().getName();
            }
            failing() {
                throw new RangeError('out of range');
            }
        }
        """;

    private final Gauge gauge = new Gauge();
    private final Map<String, ExecutorService> executors = new ConcurrentHashMap<>();
    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(LOOPS, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
        AtomicInteger threads = new AtomicInteger();
        executors.put("io", Executors.newFixedThreadPool(8, task -> new Thread(task, "io-" + threads.getAndIncrement())));
        executors.put("one", Executors.newSingleThreadExecutor(task -> new Thread(task, "one-0")));
        executors.put("virtual", Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("virtual-", 0).factory()));
        group.workers(executors::get, WORKERS);
        bean = new JsBean(group, MODULE, "Reports", gauge)
            .executedOn("io", "slow", "where", "count", "later", "timed", "items", "failing");
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        executors.values().forEach(ExecutorService::shutdownNow);
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    private <T> T on(String executor, java.util.concurrent.Callable<T> call) throws Exception {
        return executors.get(executor).submit(call).get(20, TimeUnit.SECONDS);
    }

    @Test
    void theCallingThreadRunsTheMethod() throws Exception {
        String[] names = on("io", () -> new String[] {Thread.currentThread().getName(), bean.call("slow", String.class, new Object[] {10})});
        assertEquals(names[0], names[1]);
        assertTrue(names[1].startsWith("io-"), names[1]);
        assertEquals(1, group.startedWorkers().size());
    }

    @Test
    void methodsThatBlockRunAtTheSameTime() throws Exception {
        long started = System.nanoTime();
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (int i = 0; i < WORKERS; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> bean.call("slow", String.class, new Object[] {400}), executors.get("io")));
        }
        // an event loop answers meanwhile: nothing that blocks runs on it
        Thread.sleep(100);
        long asked = System.nanoTime();
        JsBean unmarked = new JsBean(group, MODULE, "Reports", gauge);
        assertTrue(unmarked.call("where", String.class, NONE).contains("EventLoop"));
        assertTrue(System.nanoTime() - asked < TimeUnit.MILLISECONDS.toNanos(250), "an event loop was held up");
        Set<String> threads = new HashSet<>();
        for (CompletableFuture<String> call : calls) {
            threads.add(call.get(20, TimeUnit.SECONDS));
        }
        long took = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertEquals(WORKERS, threads.size());
        assertEquals(WORKERS, gauge.most.get());
        // one after another they would take 1.2 seconds, and creating three contexts is in this too
        assertTrue(took < 1100, "took " + took + " ms");
    }

    @Test
    void anExecutorHasNoMoreWorkersThanItMayHave() throws Exception {
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> bean.call("slow", String.class, new Object[] {50}), executors.get("io")));
        }
        for (CompletableFuture<String> call : calls) {
            call.get(20, TimeUnit.SECONDS);
        }
        assertEquals(WORKERS, group.startedWorkers().size());
        assertTrue(gauge.most.get() <= WORKERS, "at once: " + gauge.most.get());
        assertEquals(8, gauge.total.get());
    }

    @Test
    void aWorkerHasItsOwnObjectOfTheBean() throws Exception {
        // one thread at a time finds the first worker free, and with it the same object
        assertEquals(1, on("io", () -> bean.call("count", Integer.class, NONE)));
        assertEquals(2, on("io", () -> bean.call("count", Integer.class, NONE)));
        // the object of an event loop is another
        JsEventLoop loop = group.first();
        assertEquals(1, loop.submit(() -> bean.call("count", Integer.class, NONE)).get());
        // what every object of the bean is told reaches the object of the worker, and creates none
        bean.callOnEveryObject("reset", NONE);
        assertEquals(101, on("io", () -> bean.call("count", Integer.class, NONE)));
        assertEquals(101, loop.submit(() -> bean.call("count", Integer.class, NONE)).get());
        assertEquals(1, group.startedWorkers().size());
    }

    @Test
    void anEventLoopRunsItWhereItIsCalled() throws Exception {
        JsEventLoop loop = group.first();
        String thread = loop.submit(() -> Thread.currentThread().getName()).get();
        assertEquals(thread, loop.submit(() -> bean.call("where", String.class, NONE)).get());
        assertTrue(group.startedWorkers().isEmpty());
    }

    @Test
    void withoutAnExecutorOfTheNameALoopRunsIt() {
        JsBean unknown = new JsBean(group, MODULE, "Reports", gauge).executedOn("nowhere", "where");
        assertTrue(unknown.call("where", String.class, NONE).contains("EventLoop"));
        assertTrue(group.startedWorkers().isEmpty());
    }

    @Test
    void whatIsAwaitedGoesOnOnTheExecutor() throws Exception {
        CompletableFuture<String> stage = new CompletableFuture<>();
        CompletableFuture<String> result = on("io", () -> bean.callAsync("later", String.class, new Object[] {stage}));
        assertFalse(result.isDone());
        // settled by a thread that has nothing to do with the executor
        Thread other = new Thread(() -> stage.complete("done"), "elsewhere");
        other.start();
        String[] parts = result.get(20, TimeUnit.SECONDS).split("\\|");
        assertTrue(parts[0].startsWith("io-"), parts[0]);
        assertTrue(parts[1].startsWith("io-"), parts[1]);
        assertEquals("done", parts[2]);
    }

    @Test
    void aTimerRunsOnTheExecutor() throws Exception {
        String thread = on("io", () -> bean.callAsync("timed", String.class, NONE)).get(20, TimeUnit.SECONDS);
        assertTrue(thread.startsWith("io-"), thread);
    }

    @Test
    void anExecutorOfOneThreadServesItself() throws Exception {
        JsBean single = new JsBean(group, MODULE, "Reports", gauge).executedOn("one", "slow", "timed");
        // the thread that calls runs the method: nothing waits for a second thread the executor does not have
        assertEquals("one-0", on("one", () -> single.call("slow", String.class, new Object[] {10})));
        assertEquals("one-0", on("one", () -> single.callAsync("timed", String.class, NONE)).get(20, TimeUnit.SECONDS));
    }

    @Test
    void virtualThreadsEnterWorkers() throws Exception {
        JsBean virtual = new JsBean(group, MODULE, "Reports", gauge).executedOn("virtual", "slow");
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> virtual.call("slow", String.class, new Object[] {20}), executors.get("virtual")));
        }
        Set<String> threads = new HashSet<>();
        for (CompletableFuture<String> call : calls) {
            threads.add(call.get(20, TimeUnit.SECONDS));
        }
        assertEquals(24, threads.size());
        assertEquals(WORKERS, group.startedWorkers().size());
        assertTrue(gauge.most.get() <= WORKERS);
    }

    @Test
    void aPublisherIsServedByAWorker() throws Exception {
        List<String> items = new ArrayList<>();
        CompletableFuture<List<String>> done = new CompletableFuture<>();
        bean.callPublisher("items", String.class, NONE).subscribe(new org.reactivestreams.Subscriber<>() {
            @Override
            public void onSubscribe(org.reactivestreams.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(String item) {
                items.add(item);
            }

            @Override
            public void onError(Throwable failure) {
                done.completeExceptionally(failure);
            }

            @Override
            public void onComplete() {
                done.complete(items);
            }
        });
        for (String thread : done.get(20, TimeUnit.SECONDS)) {
            assertTrue(thread.startsWith("io-"), thread);
        }
        assertEquals(2, items.size());
    }

    @Test
    void anErrorReachesTheCallerAndTheWorkerIsFreeAgain() throws Exception {
        Throwable failure = on("io", () -> {
            try {
                bean.callVoid("failing", NONE);
                return null;
            } catch (RuntimeException e) {
                return e;
            }
        });
        assertTrue(failure instanceof JsError, String.valueOf(failure));
        assertTrue(failure.getMessage().contains("out of range"), failure.getMessage());
        assertNotEquals("", on("io", () -> bean.call("where", String.class, NONE)));
        assertEquals(1, group.startedWorkers().size());
    }

    /**
     * Counts how many calls block at the same time.
     */
    public static final class Gauge {
        final AtomicInteger now = new AtomicInteger();
        final AtomicInteger most = new AtomicInteger();
        final AtomicInteger total = new AtomicInteger();

        public void entered() {
            int running = now.incrementAndGet();
            most.accumulateAndGet(running, Math::max);
            total.incrementAndGet();
        }

        public void left() {
            now.decrementAndGet();
        }
    }
}
