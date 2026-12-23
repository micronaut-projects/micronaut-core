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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A function that JavaScript hands to Java is called on the event loop it was created on, whichever thread calls
 * it: the context of a loop takes one thread at a time, and the engine by itself would call the function on the
 * thread of the caller.
 */
class JsFunctionsTest {

    private static final int LOOPS = 4;
    private static final String MODULE = "/app/hooks.js";
    private static final String SOURCE = """
        const Thread = Java.type('java.lang.Thread');
        export class Hooks {
            constructor(registry) {
                this.registry = registry;
                this.calls = 0;
            }
            register() {
                this.registry.function((text) => {
                    let n = 0;
                    for (let i = 0; i < 200000; i++) {
                        n += i % 7;
                    }
                    this.calls++;
                    return text + ' on ' + Thread.currentThread().getName();
                });
                this.registry.supplier(() => this.calls);
                this.registry.handler((name) => 'hello ' + name);
                this.registry.later(async (name) => {
                    await null;
                    return 'later ' + name;
                });
                this.registry.runnable(() => { this.calls += 1000; });
                this.registry.failing(() => { throw new TypeError('no such thing'); });
                this.registry.promised(async (name) => name);
                this.registry.data(() => ({ title: 'a copy', pages: [1, 2] }));
                // two overloads that take a function: the parameters the function declares say which is meant
                this.registry.before((request) => {});
                this.registry.before((request, context) => {});
            }
            // a function that Java calls back on the loop it was handed over on runs there and then
            direct() {
                return this.registry.apply('direct');
            }
        }
        """;

    private final Registry registry = new Registry();
    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(LOOPS, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        JsFunctionTypes listed = new JsFunctionTypes() {
            @Override
            public void list(Listed to) {
                to.add(Handler.class, 1, String.class);
                to.add(LaterHandler.class, 1, CompletionStage.class);
                to.add(Before.class, 1, void.class);
                to.add(ContextBefore.class, 2, void.class);
            }

            @Override
            public Object function(String type, Call call) {
                if (type.equals(Handler.class.getName())) {
                    return (Handler) name -> call.call(new Object[] {name});
                }
                if (type.equals(LaterHandler.class.getName())) {
                    return (LaterHandler) name -> call.call(new Object[] {name});
                }
                if (type.equals(Before.class.getName())) {
                    return (Before) request -> call.call(new Object[] {request});
                }
                return type.equals(ContextBefore.class.getName()) ? (ContextBefore) (request, context) -> call.call(new Object[] {request, context}) : null;
            }
        };
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of(), List.of(listed)), null);
        bean = new JsBean(group, MODULE, "Hooks", registry).onOneLoop();
        bean.callVoid("register", new Object[0]);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void manyThreadsCallOneFunction() throws Exception {
        String owner = group.first().submit(() -> Thread.currentThread().getName()).get();
        Set<String> answers = ConcurrentHashMap.newKeySet();
        ExecutorService threads = Executors.newFixedThreadPool(8);
        try {
            List<CompletableFuture<Void>> running = new ArrayList<>();
            for (int thread = 0; thread < 8; thread++) {
                running.add(CompletableFuture.runAsync(() -> {
                    for (int call = 0; call < 50; call++) {
                        answers.add((String) registry.function.apply("called"));
                    }
                }, threads));
            }
            // and the other event loops, as a server calls a handler on the loop of each connection
            for (JsEventLoop loop : group.loops()) {
                running.add(loop.submit(() -> {
                    answers.add((String) registry.function.apply("called"));
                    return null;
                }));
            }
            CompletableFuture.allOf(running.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }
        assertEquals(Set.of("called on " + owner), answers);
        assertEquals(8 * 50 + LOOPS, ((Number) registry.supplier.get()).intValue());
    }

    @Test
    void theLoopOfTheFunctionCallsItThereAndThen() {
        String owner = group.first().submit(() -> Thread.currentThread().getName()).join();
        assertEquals("direct on " + owner, bean.call("direct", String.class, new Object[0]));
    }

    @Test
    void anInterfaceTheBuildListedIsCarriedToo() throws Exception {
        assertEquals("hello Fred", registry.handler.handle("Fred"));
        assertEquals("later Fred", registry.later.handle("Fred").toCompletableFuture().get(10, TimeUnit.SECONDS));
        // a caller on another loop is not made to wait for what arrives later
        JsEventLoop other = group.loops().get(LOOPS - 1);
        CompletionStage<String> asked = other.submit(() -> registry.later.handle("Barney")).get(10, TimeUnit.SECONDS);
        assertEquals("later Barney", asked.toCompletableFuture().get(10, TimeUnit.SECONDS));
    }

    @Test
    void aFunctionThatReturnsNothingHasRunWhenTheCallReturns() {
        registry.runnable.run();
        assertEquals(1000, ((Number) registry.supplier.get()).intValue());
    }

    @Test
    void whatTheFunctionThrowsReachesTheCaller() {
        JsError thrown = assertThrows(JsError.class, () -> registry.failing.run());
        assertTrue(String.valueOf(thrown.getMessage()).contains("no such thing"), thrown.toString());
        // and on the loop of the function, where nothing carries the call
        JsError there = assertThrows(JsError.class, () -> {
            try {
                group.first().submit(() -> {
                    registry.failing.run();
                    return null;
                }).join();
            } catch (java.util.concurrent.CompletionException e) {
                throw e.getCause();
            }
        });
        assertTrue(String.valueOf(there.getMessage()).contains("no such thing"), there.toString());
    }

    @Test
    void aPromiseIsRefusedWhereJavaTakesTheResultAtOnce() {
        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> registry.promised.handle("Fred"));
        assertTrue(thrown.getMessage().contains("promise"), thrown.getMessage());
    }

    @Test
    void theParametersOfAFunctionChooseAmongOverloads() {
        assertEquals(List.of("Before", "ContextBefore"), registry.before);
    }

    @Test
    void dataLeavesTheLoopAsACopy() {
        assertEquals(java.util.Map.of("title", "a copy", "pages", List.of(1, 2)), registry.data.get());
    }

    /** A functional interface of an application, which gives its result at once. */
    @FunctionalInterface
    public interface Handler {
        String handle(String name);
    }

    /** A filter of one parameter. */
    @FunctionalInterface
    public interface Before {
        void filter(Object request);
    }

    /** And the same with two, which a method is overloaded with. */
    @FunctionalInterface
    public interface ContextBefore {
        void filter(Object request, Object context);
    }

    /** One whose result arrives later. */
    @FunctionalInterface
    public interface LaterHandler {
        CompletionStage<String> handle(String name);
    }

    /** What a Java API that takes callbacks keeps of them. */
    public static final class Registry {
        volatile Function<Object, Object> function;
        volatile Supplier<Object> supplier;
        volatile Handler handler;
        volatile LaterHandler later;
        volatile Runnable runnable;
        volatile Runnable failing;
        volatile Handler promised;
        volatile Supplier<Object> data;
        final List<String> before = new java.util.concurrent.CopyOnWriteArrayList<>();

        public void before(Before given) {
            before.add("Before");
        }

        public void before(ContextBefore given) {
            before.add("ContextBefore");
        }

        public void function(Function<Object, Object> given) {
            function = given;
        }

        public void supplier(Supplier<Object> given) {
            supplier = given;
        }

        public void handler(Handler given) {
            handler = given;
        }

        public void later(LaterHandler given) {
            later = given;
        }

        public void runnable(Runnable given) {
            runnable = given;
        }

        public void failing(Runnable given) {
            failing = given;
        }

        public void promised(Handler given) {
            promised = given;
        }

        public void data(Supplier<Object> given) {
            data = given;
        }

        public Object apply(String text) {
            return function.apply(text);
        }
    }
}
