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

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The worker contexts of an application that stops take no more work: a thread that asks for one is refused, and is
 * not handed a context that is closed or about to be.
 */
class JsWorkersShutdownTest {

    private static final String CLOSED = "The application has closed its JavaScript contexts";
    private static final String MODULE = "/app/reports.js";
    private static final String SOURCE = """
        const Thread = Java.type('java.lang.Thread');
        export class Reports {
            slow(entered, millis) {
                entered.countDown();
                Thread.sleep(millis);
                return 'slept';
            }
            where() {
                return Thread.currentThread().getName();
            }
        }
        """;

    private final ExecutorService io = Executors.newFixedThreadPool(4);
    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        group = JsEventLoopGroup.create(engine, netty, new JsModuleFileSystem().module(MODULE, SOURCE), JsEventLoop.hostAccess(List.of()), null);
        // one worker, so that a second call waits for the thread that is in it
        group.workers(name -> "io".equals(name) ? io : null, 1);
        bean = new JsBean(group, MODULE, "Reports").executedOn("io", "slow", "where");
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        io.shutdownNow();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void aWorkerThatIsShutDownTakesNoWork() throws Exception {
        JsWorkerExecutor executor = new JsWorkerExecutor(io, () -> {
            throw new AssertionError("No timer is started");
        });
        executor.shutdownNow();
        AtomicBoolean ran = new AtomicBoolean();
        assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> ran.set(true)));
        assertFalse(executor.tryEnter());
        assertEquals(CLOSED, assertThrows(IllegalStateException.class, executor::enter).getMessage());
        assertNull(JsEventLoop.current());
        // nothing was left for a thread of the executor to run
        io.submit(() -> { }).get(20, TimeUnit.SECONDS);
        assertFalse(ran.get());
        assertFalse(executor.busy());
    }

    @Test
    void noWorkerIsLentOnceTheContextsAreClosed() throws Exception {
        assertTrue(io.submit(() -> bean.call("where", String.class, new Object[0])).get(20, TimeUnit.SECONDS).startsWith("pool-"));
        JsWorkers.Pool pool = group.workers("io");
        assertEquals(1, pool.workers().size());

        group.close();

        assertEquals(CLOSED, assertThrows(IllegalStateException.class, pool::tryEnter).getMessage());
        assertEquals(CLOSED, assertThrows(IllegalStateException.class, pool::enter).getMessage());
        assertEquals(CLOSED, assertThrows(IllegalStateException.class, pool::next).getMessage());
        assertNull(JsEventLoop.current());
        ExecutionException refused = assertThrows(ExecutionException.class,
            () -> io.submit(() -> bean.call("where", String.class, new Object[0])).get(20, TimeUnit.SECONDS));
        assertEquals(CLOSED, assertInstanceOf(IllegalStateException.class, refused.getCause()).getMessage());
    }

    // A worker that is still busy as the contexts close starts no timer: the scheduler that would keep it is not
    // made again once it has been shut down
    @Test
    void noTimerIsStartedOnceTheContextsAreClosed() throws Exception {
        io.submit(() -> bean.call("where", String.class, new Object[0])).get(20, TimeUnit.SECONDS);
        JsWorkerExecutor executor = java.util.Objects.requireNonNull(group.workers("io").workers().get(0).worker());

        group.close();

        assertThrows(RejectedExecutionException.class, () -> executor.schedule(() -> { }, 1, TimeUnit.MILLISECONDS));
    }

    // A thread that waits for a worker as the application stops is not let into it: neither before the context is
    // closed, which would hold up the closing, nor after.
    @Test
    void aThreadThatWaitsForAWorkerAsItIsClosedIsRefused() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        Future<String> first = io.submit(() -> bean.call("slow", String.class, new Object[] {entered, 600}));
        assertTrue(entered.await(20, TimeUnit.SECONDS));
        Future<String> second = io.submit(() -> bean.call("where", String.class, new Object[0]));
        // the second thread has come to wait for the first to leave
        Thread.sleep(200);

        group.close();

        assertEquals("slept", first.get(20, TimeUnit.SECONDS));
        ExecutionException refused = assertThrows(ExecutionException.class, () -> second.get(20, TimeUnit.SECONDS));
        assertEquals(CLOSED, assertInstanceOf(IllegalStateException.class, refused.getCause()).getMessage());
    }

    // A computation handed to a worker that a thread is in, which is closed before it comes to the computation
    @Test
    void whatAWorkerWasHandedAndDidNotRunIsRefusedWhenTheContextsAreClosed() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        Future<String> first = io.submit(() -> bean.call("slow", String.class, new Object[] {entered, 600}));
        assertTrue(entered.await(20, TimeUnit.SECONDS));
        JsEventLoop worker = group.workers("io").workers().get(0);
        CompletableFuture<String> handed = worker.submit(() -> "ran");

        group.close();

        assertEquals("slept", first.get(20, TimeUnit.SECONDS));
        ExecutionException refused = assertThrows(ExecutionException.class, () -> handed.get(5, TimeUnit.SECONDS));
        assertEquals(CLOSED, assertInstanceOf(RejectedExecutionException.class, refused.getCause()).getMessage());
        // and nothing is taken after it
        assertThrows(RejectedExecutionException.class, () -> worker.submit(() -> "late"));
    }

    // A worker that waits for another loop runs what it is handed meanwhile. What it was handed and had not come to
    // when the wait ended is refused too, where the worker was shut down meanwhile.
    @Test
    void whatAWaitingWorkerWasHandedAndDidNotRunIsRefusedOnceItIsShutDown() throws Exception {
        assertTrue(io.submit(() -> bean.call("where", String.class, new Object[0])).get(20, TimeUnit.SECONDS).startsWith("pool-"));
        JsEventLoop worker = group.workers("io").workers().get(0);
        CompletableFuture<String> held = new CompletableFuture<>();
        CountDownLatch waiting = new CountDownLatch(1);
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<String> waited = worker.submit(() -> {
            waiting.countDown();
            return JsEventLoop.waitFor(null, () -> held);
        });
        assertTrue(waiting.await(20, TimeUnit.SECONDS));
        // handed to the worker as it waits: the first is run by it, and holds it while the second is handed over
        CompletableFuture<String> first = null;
        for (int i = 0; i < 200 && first == null; i++) {
            CompletableFuture<String> handed = worker.submit(() -> {
                running.countDown();
                try {
                    release.await(20, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "ran";
            });
            if (running.await(100, TimeUnit.MILLISECONDS)) {
                first = handed;
            }
        }
        assertNotNull(first);
        CompletableFuture<String> second = worker.submit(() -> "late");
        held.complete("ended");
        Objects.requireNonNull(worker.worker()).shutdownNow();
        release.countDown();

        assertEquals("ran", first.get(20, TimeUnit.SECONDS));
        assertEquals("ended", waited.get(20, TimeUnit.SECONDS));
        ExecutionException refused = assertThrows(ExecutionException.class, () -> second.get(5, TimeUnit.SECONDS));
        assertInstanceOf(RejectedExecutionException.class, refused.getCause());
    }

    // What creates a worker enters it first. If the context cannot be created the thread is in no worker afterwards.
    @Test
    void aThreadIsInNoWorkerAfterOneCouldNotBeCreated() throws Exception {
        // the engine refuses a context that is not configured as its others are
        JsWorkers workers = new JsWorkers(group, engine, new JsModuleFileSystem(), JsEventLoop.hostAccess(List.of()), null, name -> io, 1);
        JsWorkers.Pool pool = workers.pool("io");
        assertThrows(RuntimeException.class, pool::tryEnter);
        assertNull(JsEventLoop.current());
        assertTrue(pool.workers().isEmpty());
        workers.close();
    }
}
