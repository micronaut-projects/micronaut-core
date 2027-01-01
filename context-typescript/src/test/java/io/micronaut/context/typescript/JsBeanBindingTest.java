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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What a bean is bound to is decided once, whichever threads come to it at the same time.
 */
class JsBeanBindingTest {

    private static final Object[] NONE = new Object[0];
    private static final String MODULE = "/app/counter.js";
    private static final String SOURCE = """
        export class Counter {
            constructor() {
                this.calls = 0;
            }
            count() {
                return ++this.calls;
            }
        }
        """;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        group = JsEventLoopGroup.create(engine, netty, new JsModuleFileSystem().module(MODULE, SOURCE), JsEventLoop.hostAccess(List.of()), null);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    // An object Java created outside an application context is one object, on the loop that calls it first. Two
    // loops that call it at the same time still find one object: one of them carries its call to the other.
    @Test
    void twoLoopsThatCallAnUnboundObjectTogetherFindOneObject() throws Exception {
        JsEventLoop first = group.loops().get(0);
        JsEventLoop second = group.loops().get(1);
        for (int round = 0; round < 2000; round++) {
            JsBean bean = new JsBean(MODULE, "Counter");
            CountDownLatch ready = new CountDownLatch(2);
            AtomicBoolean go = new AtomicBoolean();
            CompletableFuture<Integer> one = first.submit(() -> counted(bean, ready, go));
            CompletableFuture<Integer> other = second.submit(() -> counted(bean, ready, go));
            ready.await(20, TimeUnit.SECONDS);
            go.set(true);
            int total = one.get(20, TimeUnit.SECONDS) + other.get(20, TimeUnit.SECONDS);
            // one object counted both calls: one loop was answered 1 and the other 2
            assertEquals(3, total, "round " + round);
        }
    }

    private static int counted(JsBean bean, CountDownLatch ready, AtomicBoolean go) {
        ready.countDown();
        // both loops are let go at the same moment, which a latch would wake one after the other
        while (!go.get()) {
            Thread.onSpinWait();
        }
        Integer count = bean.call("count", Integer.class, NONE);
        return count == null ? 0 : count;
    }
}
