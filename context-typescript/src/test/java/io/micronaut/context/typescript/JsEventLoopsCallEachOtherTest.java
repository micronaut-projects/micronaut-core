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
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Event loops that need each other to answer answer each other, whenever the call of one arrives at the other.
 */
class JsEventLoopsCallEachOtherTest {

    // a call that arrives between two steps of the other loop is one in several thousand
    private static final int CALLS = 40_000;
    private static final int AT_ONCE = 8;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(3, NioIoHandler.newFactory());
        group = JsEventLoopGroup.create(engine, netty, new JsModuleFileSystem(), JsEventLoop.hostAccess(List.of()), null);
    }

    @AfterEach
    void stop() {
        // loops that wait for each other for ever are not waited for
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).awaitUninterruptibly(5, TimeUnit.SECONDS);
        engine.close(true);
    }

    // The loop that is called hands its call back before the loop that calls has got as far as to wait
    @Test
    void aLoopIsCalledBackBeforeItHasHandedItsCallOver() throws Exception {
        JsEventLoop calling = group.loops().get(0);
        JsEventLoop called = group.loops().get(1);
        CountDownLatch calledBack = new CountDownLatch(1);
        CompletableFuture<String> answered = calling.submit(() -> JsEventLoop.waitFor(null, () -> {
            CompletableFuture<String> answer = called.submit(() -> {
                CompletableFuture<String> back = calling.submit(() -> "answered");
                calledBack.countDown();
                return back.join();
            });
            try {
                assertTrue(calledBack.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return answer;
        }));
        assertEquals("answered", answered.get(10, TimeUnit.SECONDS));
    }

    @Test
    void aFunctionOfAnotherLoopCallsTheFunctionItIsHanded() throws Exception {
        JsEventLoop calling = group.loops().get(0);
        Function<Object, Object> callsBack = function(group.loops().get(1), "(callback) => callback(1) + 1");
        Function<Object, Object> callback = function(calling, "(x) => x + 2");
        CompletableFuture<Void> all = calls(calling, () -> assertEquals(4, ((Number) callsBack.apply(callback)).intValue()));
        all.get(60, TimeUnit.SECONDS);
    }

    @Test
    void twoLoopsCallEachOtherAtOnce() throws Exception {
        inARing(group.loops().subList(0, 2));
    }

    @Test
    void eachOfThreeLoopsCallsTheNextAtOnce() throws Exception {
        inARing(group.loops());
    }

    private static void inARing(List<JsEventLoop> loops) throws Exception {
        List<Function<Object, Object>> functions = new ArrayList<>();
        for (JsEventLoop loop : loops) {
            functions.add(function(loop, "(x) => x + 1"));
        }
        List<CompletableFuture<Void>> all = new ArrayList<>();
        for (int i = 0; i < loops.size(); i++) {
            Function<Object, Object> next = functions.get((i + 1) % loops.size());
            all.add(calls(loops.get(i), () -> assertEquals(2, ((Number) next.apply(1)).intValue())));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    private static Function<Object, Object> function(JsEventLoop loop, String source) throws Exception {
        return (Function<Object, Object>) loop.<Object>submit(() -> loop.context().eval("js", source).as(Function.class)).get(20, TimeUnit.SECONDS);
    }

    // Has a loop make a call again and again, each as a task of its own, with some of them queued at any time
    private static CompletableFuture<Void> calls(JsEventLoop loop, Runnable call) {
        List<CompletableFuture<Void>> chains = new ArrayList<>();
        for (int i = 0; i < AT_ONCE; i++) {
            CompletableFuture<Void> ended = new CompletableFuture<>();
            again(loop, call, CALLS / AT_ONCE, ended);
            chains.add(ended);
        }
        return CompletableFuture.allOf(chains.toArray(CompletableFuture[]::new));
    }

    private static void again(JsEventLoop loop, Runnable call, int left, CompletableFuture<Void> ended) {
        loop.queue(() -> {
            try {
                call.run();
            } catch (Throwable e) {
                ended.completeExceptionally(e);
                return;
            }
            if (left == 1) {
                ended.complete(null);
            } else {
                again(loop, call, left - 1, ended);
            }
        });
    }
}
