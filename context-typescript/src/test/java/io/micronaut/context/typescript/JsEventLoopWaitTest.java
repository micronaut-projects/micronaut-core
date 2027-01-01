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

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.core.propagation.ThreadPropagatedContextElement;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An event loop that waits for a call it carried to another loop runs what it is handed as it waits, whoever hands
 * it over, and an interrupt ends the wait.
 */
class JsEventLoopWaitTest {

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsEventLoop waits;
    private JsEventLoop other;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        group = JsEventLoopGroup.create(engine, netty, new JsModuleFileSystem(), JsEventLoop.hostAccess(List.of()), null);
        waits = group.loops().get(0);
        other = group.loops().get(1);
    }

    @AfterEach
    void stop() throws Exception {
        threads.shutdownNow();
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    // The loop that is waited for needs a thread that is no event loop, as a blocking call of Java has one, and that
    // thread needs the loop that waits.
    @Test
    void aWaitingLoopRunsWhatAThreadThatIsNoLoopHandsIt() throws Exception {
        CompletableFuture<String> answered = waits.submit(() -> JsEventLoop.waitFor(null, () -> other.submit(() -> {
            try {
                return threads.submit(() -> waits.submit(() -> "answered by the waiting loop").get(5, TimeUnit.SECONDS)).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                return "not answered: " + e;
            }
        })));
        assertEquals("answered by the waiting loop", answered.get(20, TimeUnit.SECONDS));
    }

    // What a waiting loop runs meanwhile is no part of the call that waits
    @Test
    void whatAWaitingLoopIsHandedRunsWithoutTheContextOfTheCallThatWaits() throws Exception {
        CompletableFuture<String> held = new CompletableFuture<>();
        Supplier<String> named = () -> PropagatedContext.getOrEmpty().find(Named.class).map(Named::name).orElse("none");
        CompletableFuture<String> ended = PropagatedContext.empty().plus(new Named("the call that waits")).propagate(
            () -> waits.submit(() -> JsEventLoop.waitFor(null, () -> held) + " with " + named.get()));
        try {
            awaitTheWait();
            // handed over by a thread that has no context, and by one that has another
            assertEquals("none", waits.submit(named).get(10, TimeUnit.SECONDS));
            assertEquals("another call", PropagatedContext.empty().plus(new Named("another call")).propagate(() -> waits.submit(named)).get(10, TimeUnit.SECONDS));
            CompletableFuture<String> executed = new CompletableFuture<>();
            waits.execute(() -> executed.complete(named.get()));
            assertEquals("none", executed.get(10, TimeUnit.SECONDS));
        } finally {
            held.complete("ended");
        }
        // and the call that waited goes on with its own
        assertEquals("ended with the call that waits", ended.get(10, TimeUnit.SECONDS));
    }

    private record Named(String name) implements PropagatedContextElement {
    }

    // A limit: what an element of the context keeps in the thread, as the diagnostic context of a logger, is put
    // there when the call that waits starts and taken away when it ends. The loop cannot take it away in between, so
    // a task that brings no context of its own runs with it.
    @Test
    void whatTheCallThatWaitsKeepsInTheThreadIsStillThereForWhatTheLoopIsHanded() throws Exception {
        CompletableFuture<String> held = new CompletableFuture<>();
        ThreadLocal<String> kept = new ThreadLocal<>();
        Supplier<String> read = () -> String.valueOf(kept.get());
        CompletableFuture<String> ended = PropagatedContext.empty().plus(new Kept(kept, "of the call that waits")).propagate(
            () -> waits.submit(() -> JsEventLoop.waitFor(null, () -> held)));
        try {
            awaitTheWait();
            assertEquals("of the call that waits", waits.submit(read).get(10, TimeUnit.SECONDS));
            // a task that brings a context has what its own element keeps
            assertEquals("of another call", PropagatedContext.empty().plus(new Kept(kept, "of another call")).propagate(() -> waits.submit(read)).get(10, TimeUnit.SECONDS));
        } finally {
            held.complete("ended");
        }
        assertEquals("ended", ended.get(10, TimeUnit.SECONDS));
        // and nothing of it is left when the call has ended
        assertEquals("null", waits.submit(read).get(10, TimeUnit.SECONDS));
    }

    private record Kept(ThreadLocal<String> local, String value) implements ThreadPropagatedContextElement<String> {

        @Override
        public String updateThreadContext() {
            String before = local.get();
            local.set(value);
            return before;
        }

        @Override
        public void restoreThreadContext(String before) {
            if (before == null) {
                local.remove();
            } else {
                local.set(before);
            }
        }
    }

    @Test
    void anInterruptEndsTheWait() throws Exception {
        CompletableFuture<String> never = new CompletableFuture<>();
        AtomicReference<Thread> thread = new AtomicReference<>();
        try {
            CompletableFuture<String> ended = waits.submit(() -> {
                thread.set(Thread.currentThread());
                try {
                    return JsEventLoop.waitFor(null, () -> never);
                } catch (IllegalStateException e) {
                    // the thread is told again that it was interrupted, and the loop forgets it before its next task
                    return e.getMessage() + ", interrupted: " + Thread.interrupted();
                }
            });
            awaitTheWait();
            thread.get().interrupt();
            assertEquals("Interrupted while waiting for a call that was carried to another event loop, interrupted: true", ended.get(10, TimeUnit.SECONDS));
            // the loop goes on
            assertEquals("next", waits.submit(() -> "next").get(10, TimeUnit.SECONDS));
        } finally {
            never.complete("late");
        }
    }

    // The watch of blocked loops asks a loop to come back: a loop that waits has not, whatever it runs meanwhile
    @Test
    void aWaitingLoopLeavesWhatIsQueuedBehindTheWait() throws Exception {
        CompletableFuture<String> held = new CompletableFuture<>();
        List<String> order = new CopyOnWriteArrayList<>();
        CountDownLatch ran = new CountDownLatch(1);
        CompletableFuture<String> ended = waits.submit(() -> {
            String value = JsEventLoop.waitFor(null, () -> held);
            order.add("the wait ended");
            return value;
        });
        try {
            awaitTheWait();
            waits.queue(() -> order.add("queued"));
            waits.execute(() -> {
                order.add("handed over");
                ran.countDown();
            });
            assertTrue(ran.await(20, TimeUnit.SECONDS));
        } finally {
            held.complete("done");
        }
        assertEquals("done", ended.get(20, TimeUnit.SECONDS));
        assertEquals("flushed", waits.submit(() -> "flushed").get(20, TimeUnit.SECONDS));
        assertEquals(List.of("handed over", "the wait ended", "queued"), order);
    }

    // A publisher signals in order, and so its items reach JavaScript in order: one signalled before the loop began
    // to wait is not overtaken by one signalled while it waits, which it may run as it waits
    @Test
    void theSignalsOfAPublisherKeepTheirOrderWhileTheLoopWaits() throws Exception {
        AtomicReference<Subscriber<? super Object>> subscriber = new AtomicReference<>();
        Publisher<Object> publisher = given -> {
            subscriber.set(given);
            given.onSubscribe(new Subscription() {
                @Override
                public void request(long n) {
                }

                @Override
                public void cancel() {
                }
            });
        };
        List<String> items = new CopyOnWriteArrayList<>();
        // what for await asks of the publisher: two calls of next()
        waits.submit(() -> {
            Value iterator = waits.context().asValue(JsPublisherIterator.subscribe(waits, publisher, null));
            Value record = waits.context().eval("js", "(record) => [(item) => record('item ' + item), () => record('done'), (e) => record('failed ' + e)]")
                .execute((ProxyExecutable) arguments -> items.add(arguments[0].asString()));
            for (int i = 0; i < 2; i++) {
                iterator.invokeMember("request", record.getArrayElement(0), record.getArrayElement(1), record.getArrayElement(2));
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
        CompletableFuture<String> held = new CompletableFuture<>();
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        CompletableFuture<String> ended = waits.submit(() -> {
            busy.countDown();
            try {
                assertTrue(proceed.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return JsEventLoop.waitFor(null, () -> held);
        });
        try {
            assertTrue(busy.await(10, TimeUnit.SECONDS));
            // the first item is signalled while the loop is busy, before it waits: it is queued behind the task
            subscriber.get().onNext("1");
            proceed.countDown();
            awaitTheWait();
            // the second while it waits
            subscriber.get().onNext("2");
            // what is handed over after it has run, or is kept, by now
            assertEquals("ran", waits.submit(() -> "ran").get(10, TimeUnit.SECONDS));
        } finally {
            held.complete("done");
        }
        assertEquals("done", ended.get(10, TimeUnit.SECONDS));
        assertEquals("flushed", waits.submit(() -> "flushed").get(10, TimeUnit.SECONDS));
        assertEquals(List.of("item 1", "item 2"), items);
    }

    // Returns once the loop is in its wait: there it runs what it is handed, and until then it leaves that queued
    private void awaitTheWait() throws InterruptedException {
        CountDownLatch waiting = new CountDownLatch(1);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        do {
            waits.execute(waiting::countDown);
        } while (!waiting.await(10, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline);
        assertEquals(0, waiting.getCount(), "The loop did not come to wait");
    }
}
