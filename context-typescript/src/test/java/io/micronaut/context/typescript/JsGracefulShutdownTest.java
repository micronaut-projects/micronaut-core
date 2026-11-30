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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an application that shuts down gracefully waits for: the event loops have nothing left to finish once no call
 * of Java waits for a promise and no JavaScript awaits Java, and they go on taking calls until then.
 */
class JsGracefulShutdownTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final String MODULE = "/app/orders.js";
    private static final String SOURCE = """
        export class Orders {
            // settles when Java completes the stage it is given
            async placed(stage) {
                return 'placed ' + await stage;
            }
            // nobody awaits what this begins
            begin(stage) {
                stage.then((value) => { globalThis.begun = value; });
                return 'begun';
            }
            begun() {
                return String(globalThis.begun);
            }
            now() {
                return 'now';
            }
            // gives one item, and then waits for a stage before the next
            async *shipped(stage) {
                yield 'first';
                yield await stage;
            }
            // iterates a publisher of Java, and nobody awaits it
            iterate(items) {
                (async () => {
                    for await (const item of items) {
                        globalThis.iterated = item;
                    }
                })();
                return 'iterating';
            }
            iterated() {
                return String(globalThis.iterated);
            }
        }
        """;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        group = JsEventLoopGroup.create(engine, netty, new JsModuleFileSystem().module(MODULE, SOURCE), JsEventLoop.hostAccess(List.of()), null);
        bean = new JsBean(group, MODULE, "Orders");
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void loopsThatHaveNothingToFinishAreIdleAtOnce() throws Exception {
        assertEquals("now", bean.call("now", STRING));
        group.idle().get(20, TimeUnit.SECONDS);
        assertEquals(0, group.unfinished());
    }

    @Test
    void aCallThatWaitsForAPromiseIsWaitedFor() throws Exception {
        CompletableFuture<String> paid = new CompletableFuture<>();
        CompletableFuture<String> placed = bean.callAsync("placed", STRING, paid);
        CompletableFuture<Void> idle = group.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        assertFalse(placed.isDone());
        // the call of Java that waits, and the stage its JavaScript awaits
        assertEquals(2, group.unfinished());
        // the loops take calls as they are waited for
        assertEquals("now", bean.call("now", STRING));
        paid.complete("paid");
        assertEquals("placed paid", placed.get(20, TimeUnit.SECONDS));
        idle.get(20, TimeUnit.SECONDS);
        assertEquals(0, group.unfinished());
    }

    @Test
    void whatJavaScriptAwaitsOfJavaIsWaitedForThoughNoCallWaitsForIt() throws Exception {
        JsEventLoop loop = group.first();
        CompletableFuture<String> sent = new CompletableFuture<>();
        JsBean onFirst = new JsBean(group, MODULE, "Orders");
        assertEquals("begun", loop.submit(() -> onFirst.call("begin", STRING, sent)).get(20, TimeUnit.SECONDS));
        CompletableFuture<Void> idle = group.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        assertEquals(1, group.unfinished());
        sent.complete("sent");
        idle.get(20, TimeUnit.SECONDS);
        assertEquals("sent", loop.submit(() -> onFirst.call("begun", STRING)).get(20, TimeUnit.SECONDS));
    }

    @Test
    void anItemThatForAwaitAsksAPublisherOfJavaForIsWaitedFor() throws Exception {
        JsEventLoop loop = group.first();
        CompletableFuture<String> sent = new CompletableFuture<>();
        JsBean onFirst = new JsBean(group, MODULE, "Orders");
        assertEquals("iterating", loop.submit(() -> onFirst.call("iterate", STRING, Flux.from(Mono.fromFuture(sent)))).get(20, TimeUnit.SECONDS));
        CompletableFuture<Void> idle = group.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        assertEquals(1, group.unfinished());
        sent.complete("sent");
        idle.get(20, TimeUnit.SECONDS);
        assertEquals("sent", loop.submit(() -> onFirst.call("iterated", STRING)).get(20, TimeUnit.SECONDS));
        assertEquals(0, group.unfinished());
    }

    // A stage that refuses to be told of, which rejects what awaits it: nothing is left unfinished
    @Test
    void aStageThatCannotBeAwaitedLeavesNothingUnfinished() throws Exception {
        CompletableFuture<String> refusing = new CompletableFuture<>() {
            @Override
            public CompletableFuture<String> whenComplete(java.util.function.BiConsumer<? super String, ? super Throwable> action) {
                throw new IllegalStateException("refused");
            }
        };
        ExecutionException failed = assertThrows(ExecutionException.class, () -> bean.callAsync("placed", STRING, refusing).get(20, TimeUnit.SECONDS));
        assertTrue(String.valueOf(failed.getCause().getMessage()).contains("refused"), String.valueOf(failed.getCause()));
        group.idle().get(20, TimeUnit.SECONDS);
        assertEquals(0, group.unfinished());
    }

    // What ends twice does not make the loop idle while something else is still unfinished
    @Test
    void whatEndsMoreOftenThanItBeganLeavesNothingBelowNothing() throws Exception {
        JsEventLoop loop = group.first();
        loop.submit(() -> {
            loop.finished();
            loop.began();
            return null;
        }).get(20, TimeUnit.SECONDS);
        CompletableFuture<Boolean> idle = loop.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        loop.submit(() -> {
            loop.finished();
            return null;
        }).get(20, TimeUnit.SECONDS);
        assertFalse(idle.get(20, TimeUnit.SECONDS));
    }

    // A loop that closes finishes nothing any more: whoever waited for it is told
    @Test
    void whoWaitsForALoopThatClosesIsTold() throws Exception {
        JsEventLoop loop = group.first();
        loop.submit(() -> {
            loop.began();
            return null;
        }).get(20, TimeUnit.SECONDS);
        CompletableFuture<Boolean> idle = loop.idle();
        CompletableFuture<Void> groupIdle = group.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        loop.close();
        assertFalse(idle.get(20, TimeUnit.SECONDS));
        // the group, which asks again, finds that the loop has nothing left
        groupIdle.get(20, TimeUnit.SECONDS);
        assertEquals(0, group.unfinished());
    }

    @Test
    void anItemThatIsComputedIsWaitedForUntilItsSubscriberCancels() throws Exception {
        CompletableFuture<String> never = new CompletableFuture<>();
        CountDownLatch first = new CountDownLatch(1);
        CompletableFuture<Subscription> subscribed = new CompletableFuture<>();
        bean.callPublisher("shipped", STRING, never).subscribe(new Subscriber<>() {
            @Override
            public void onSubscribe(Subscription subscription) {
                subscribed.complete(subscription);
                subscription.request(2);
            }

            @Override
            public void onNext(String item) {
                first.countDown();
            }

            @Override
            public void onError(Throwable failure) {
            }

            @Override
            public void onComplete() {
            }
        });
        assertTrue(first.await(20, TimeUnit.SECONDS));
        // the second item waits for a stage that never completes
        CompletableFuture<Void> idle = group.idle();
        assertThrows(TimeoutException.class, () -> idle.get(300, TimeUnit.MILLISECONDS));
        subscribed.get(20, TimeUnit.SECONDS).cancel();
        // the step is given up: nobody waits for it, though what the generator awaits is still awaited
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (group.unfinished() != 1 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertEquals(1, group.unfinished());
        never.complete("second");
        idle.get(20, TimeUnit.SECONDS);
        assertEquals(0, group.unfinished());
    }
}
