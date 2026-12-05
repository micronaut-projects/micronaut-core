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
import io.netty.util.concurrent.EventExecutor;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measures what the programming model of decision D3 rests on: one Java object that stands for a TypeScript bean,
 * one JavaScript object per event loop behind it, and what can and cannot pass between the contexts.
 */
class ProgrammingModelProbeTest {

    private static final int LOOPS = 4;
    private static final String MODULE = "/app/counter.js";
    private static final String SOURCE = """
        // state of the module: every context that imports the module has its own
        let created = 0;
        export class Counter {
            constructor(shared) {
                this.id = ++created;
                this.count = 0;
                this.shared = shared;
            }
            increment() {
                this.shared.incrementAndGet();
                return ++this.count;
            }
            describe(other) {
                return other.count;
            }
        }
        export const instances = () => created;
        export const hold = (gate) => gate.hold();
        """;

    private Engine engine;
    private EventLoopGroup group;
    private final List<JsEventLoop> loops = new ArrayList<>();

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        group = new MultiThreadIoEventLoopGroup(LOOPS, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        for (EventExecutor executor : group) {
            loops.add(JsEventLoop.create(engine, executor, modules));
        }
    }

    @AfterEach
    void stop() throws Exception {
        for (JsEventLoop loop : loops) {
            loop.close();
        }
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void oneJavaObjectStandsForOneJavaScriptObjectPerLoop() throws Exception {
        AtomicInteger shared = new AtomicInteger();
        CounterStub counter = new CounterStub(loops, shared);

        // A call on a loop's thread runs in that loop's context, on that loop's object
        for (JsEventLoop loop : loops) {
            assertEquals(1, loop.submit(counter::increment).get());
            assertEquals(2, loop.submit(counter::increment).get());
        }
        // Each context created exactly one object, and counted it in its own copy of the module's state
        for (JsEventLoop loop : loops) {
            assertEquals(1, loop.submit(() -> loop.importModule(MODULE).getMember("instances").execute().asInt()).get());
        }
        // What the objects share is the Java object they were given
        assertEquals(2 * LOOPS, shared.get());

        // A call from a thread that is no event loop is carried to one, and the caller waits for it
        int before = shared.get();
        assertTrue(counter.increment() >= 3);
        assertEquals(before + 1, shared.get());
    }

    @Test
    void aJavaScriptObjectOfAnotherContextWorksOnlyWhileItsContextIsIdle() throws Exception {
        JsEventLoop first = loops.get(0);
        JsEventLoop second = loops.get(1);
        AtomicInteger shared = new AtomicInteger();
        Value foreign = first.submit(() -> first.importModule(MODULE).getMember("Counter").newInstance(shared)).get();
        Supplier<Integer> readForeign = () -> {
            Value own = second.importModule(MODULE).getMember("Counter").newInstance(shared);
            return own.invokeMember("describe", foreign).asInt();
        };

        // The contexts share an engine, so the object is accepted, and reading it enters its context from this thread.
        // While the first loop is idle that goes unnoticed
        assertEquals(0, second.submit(readForeign).get());

        // While the first loop is running JavaScript it is refused: the same code fails under load
        Gate gate = new Gate();
        CompletableFuture<Object> busy = first.submit(() -> first.importModule(MODULE).getMember("hold").execute(gate));
        gate.entered.await();
        ExecutionException failure = assertThrows(ExecutionException.class, () -> second.submit(readForeign).get());
        gate.release.countDown();
        busy.get();
        System.out.println("[probe] object of a busy context: " + failure.getCause().getClass().getSimpleName() + ": " + failure.getCause().getMessage());

        // What does cross safely: a Java object, as it is, and data copied out of the context. The copy is given
        // to JavaScript as an object with properties; a Java record would show methods instead
        Map<String, Object> copy = first.submit(() -> Map.<String, Object>of("count", foreign.getMember("count").asInt())).get();
        assertEquals(0, second.submit(() -> {
            Value own = second.importModule(MODULE).getMember("Counter").newInstance(shared);
            return own.invokeMember("describe", ProxyObject.fromMap(copy)).asInt();
        }).get());
    }

    /** Keeps a context busy: JavaScript calls it and waits inside the call. */
    public static final class Gate {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        public void hold() throws InterruptedException {
            entered.countDown();
            release.await();
        }
    }

    @Test
    void measuresWhatACallCostsFromEachKindOfThread() throws Exception {
        AtomicInteger shared = new AtomicInteger();
        CounterStub counter = new CounterStub(loops, shared);
        JsEventLoop loop = loops.get(0);
        int warmup = 200_000;
        int calls = 200_000;

        // on the loop's own thread: no hop
        loop.submit(() -> run(counter, warmup)).get();
        long inline = loop.submit(() -> time(counter, calls)).get();

        // from a platform thread and from a virtual thread: a hop to a loop and back, the caller parked meanwhile
        run(counter, warmup / 4);
        long platform = time(counter, calls / 4);
        long virtual;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            executor.submit(() -> run(counter, warmup / 4)).get();
            virtual = executor.submit(() -> time(counter, calls / 4)).get();
        }
        System.out.printf("[probe] one call: on the loop %d ns, from a platform thread %d ns, from a virtual thread %d ns%n",
            inline / calls, platform / (calls / 4), virtual / (calls / 4));

        // the first call on a loop creates the object there
        CounterStub fresh = new CounterStub(loops, shared);
        JsEventLoop cold = loops.get(3);
        long first = cold.submit(() -> {
            long start = System.nanoTime();
            fresh.increment();
            return System.nanoTime() - start;
        }).get();
        System.out.printf("[probe] first call on a loop, which creates the object: %d us%n", first / 1000);
    }

    private static int run(CounterStub counter, int calls) {
        int last = 0;
        for (int i = 0; i < calls; i++) {
            last = counter.increment();
        }
        return last;
    }

    private static long time(CounterStub counter, int calls) {
        long start = System.nanoTime();
        run(counter, calls);
        return System.nanoTime() - start;
    }

    /**
     * What a generated type would be: one Java object for the bean, which finds the JavaScript object of the event
     * loop it is called on, creates it on the first call there, and carries a call from any other thread to a loop.
     */
    static final class CounterStub {
        private final List<JsEventLoop> loops;
        private final Map<Thread, JsEventLoop> byThread = new ConcurrentHashMap<>();
        private final Map<JsEventLoop, Value> instances = new ConcurrentHashMap<>();
        private final AtomicInteger next = new AtomicInteger();
        private final AtomicInteger shared;

        CounterStub(List<JsEventLoop> loops, AtomicInteger shared) {
            this.loops = loops;
            this.shared = shared;
        }

        int increment() {
            return call(loop -> instance(loop).invokeMember("increment").asInt());
        }

        private <T> T call(java.util.function.Function<JsEventLoop, T> invocation) {
            JsEventLoop current = current();
            if (current != null) {
                return invocation.apply(current);
            }
            JsEventLoop assigned = loops.get(Math.floorMod(next.getAndIncrement(), loops.size()));
            Supplier<T> task = () -> invocation.apply(assigned);
            CompletableFuture<T> result = assigned.submit(task);
            return result.join();
        }

        private Value instance(JsEventLoop loop) {
            return instances.computeIfAbsent(loop, l -> l.importModule(MODULE).getMember("Counter").newInstance(shared));
        }

        private @org.jspecify.annotations.Nullable JsEventLoop current() {
            Thread thread = Thread.currentThread();
            JsEventLoop known = byThread.get(thread);
            if (known != null) {
                return known;
            }
            for (JsEventLoop loop : loops) {
                if (loop.inEventLoop()) {
                    byThread.put(thread, loop);
                    return loop;
                }
            }
            return null;
        }
    }
}
