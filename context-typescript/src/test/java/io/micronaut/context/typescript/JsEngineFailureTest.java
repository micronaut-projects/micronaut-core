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
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An error inside the engine is none JavaScript can catch, and leaves the promise of the function it ends unsettled:
 * a call of Java that waits for it fails, and no other call does.
 */
class JsEngineFailureTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final String MODULE = "/app/failing.js";
    // GraalJS fails to choose between these overloads, with an assertion of its own, for fractions beside a whole
    // number. Assertions are on in a test.
    private static final String SOURCE = """
        const Vectors = Java.type("io.micronaut.context.typescript.JsEngineFailureTest$Vectors");
        const breakEngine = () => Vectors.of(0.2, 0.9, 0);
        const gates = {};
        const gate = (name) => gates[name] ??= Promise.withResolvers();

        export const breaks = async (name) => {
            const context = __micronautContext();
            let bound;
            try {
                __micronautValue(await __micronautValue(gate(name).promise, bound && (bound = bound())), bound = __micronautResume(context));
                breakEngine();
            } finally {
                bound && bound();
            }
            return "went on";
        };
        export const waits = async (name) => {
            await gate(name).promise;
            return "went on";
        };
        export const waitsForJava = async (stage) => stage;
        export const sleeps = async (name, millis) => {
            await gate(name).promise;
            await new Promise((resolve) => setTimeout(resolve, millis));
            return "slept";
        };
        export const polls = async (name) => {
            await gate(name).promise;
            for (let i = 0; i < 50; i++) {
                await new Promise((resolve) => setImmediate(resolve));
            }
            return "polled";
        };
        export async function* generates(name) {
            yield "first";
            await gate(name).promise;
            breakEngine();
        }
        export const open = (name) => gate(name).resolve();
        """;

    private final Queue<Throwable> uncaught = new ConcurrentLinkedQueue<>();
    private Engine engine;
    private ScheduledExecutorService thread;
    private JsEventLoopGroup group;
    private JsEventLoop loop;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        thread = Executors.newSingleThreadScheduledExecutor();
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        group = JsEventLoopGroup.create(engine, List.of(thread), modules, JsEventLoop.hostAccess(List.of()), null);
        loop = group.first();
        loop.onUncaughtError(uncaught::add);
    }

    @AfterEach
    void stop() {
        group.close();
        thread.shutdownNow();
        engine.close();
    }

    @Test
    void aCallWhoseFunctionTheEngineEndedFails() throws Exception {
        CompletableFuture<String> call = call(null, "breaks", "a");

        open("a");

        assertEngineFailed(call);
        assertTrue(uncaught.remove() instanceof PolyglotException failure && failure.isInternalError());
        // the loop has nothing left to finish, and goes on
        assertEquals(0, loop.unfinished());
        open("b");
        assertEquals("went on", call(null, "waits", "b").get(20, TimeUnit.SECONDS));
    }

    @Test
    void aCallThatSomethingStillSettlesIsLeftAlone() throws Exception {
        CompletableFuture<String> stage = new CompletableFuture<>();
        CompletableFuture<String> waitsForJava = call(null, "waitsForJava", stage);
        // all of the same promise, and so one after the other
        CompletableFuture<String> before = call(null, "waits", "a");
        CompletableFuture<String> sleeps = call(null, "sleeps", "a", 200);
        CompletableFuture<String> polls = call(null, "polls", "a");
        CompletableFuture<String> broken = call(null, "breaks", "a");
        CompletableFuture<String> dropped = call(null, "waits", "a");

        open("a");

        assertEquals("polled", polls.get(20, TimeUnit.SECONDS));
        assertEquals("slept", sleeps.get(20, TimeUnit.SECONDS));
        // while something may still settle its promise, as far as the loop can tell
        assertFalse(broken.isDone());
        assertFalse(before.isDone());
        assertFalse(dropped.isDone());
        stage.complete("answered");
        assertEquals("answered", waitsForJava.get(20, TimeUnit.SECONDS));
        assertEngineFailed(broken);
        // the engine drops what it was to do next: to tell what the first one returned, and to go on with the last one
        assertEngineFailed(before);
        assertEngineFailed(dropped);
    }

    @Test
    void theCallsOfARequestFailAtOnce() throws Exception {
        CompletableFuture<String> stage = new CompletableFuture<>();
        CompletableFuture<String> other = call("other", "waitsForJava", stage);
        CompletableFuture<String> broken = call("acme", "breaks", "a");

        open("a");

        assertEngineFailed(broken);
        assertFalse(other.isDone());
        stage.complete("answered");
        assertEquals("answered", other.get(20, TimeUnit.SECONDS));
    }

    @Test
    void aContextThatAFunctionBroughtBackIsLetGoOf() throws Exception {
        CompletableFuture<String> broken = call("acme", "breaks", "a");

        open("a");

        assertEngineFailed(broken);
        CompletableFuture<PropagatedContext> next = new CompletableFuture<>();
        loop.queue(() -> next.complete(JsPropagation.current()));
        assertNull(next.get(20, TimeUnit.SECONDS));
    }

    @Test
    void theSubscriberOfAGeneratorTheEngineEndedIsTold() throws Exception {
        Publisher<String> publisher = loop.submit(() -> loop.toPublisher(function("generates").execute("a"), STRING)).get(20, TimeUnit.SECONDS);
        Queue<String> items = new ConcurrentLinkedQueue<>();
        CompletableFuture<Void> all = Flux.from(publisher).doOnNext(item -> {
            items.add(item);
            open("a");
        }).then().toFuture();

        assertEngineFailed(all);
        assertEquals(List.of("first"), List.copyOf(items));
        assertEquals(0, loop.unfinished());
    }

    private static void assertEngineFailed(CompletableFuture<?> call) {
        ExecutionException failed = assertThrows(ExecutionException.class, () -> call.get(20, TimeUnit.SECONDS));
        IllegalStateException failure = assertInstanceOf(IllegalStateException.class, failed.getCause());
        assertTrue(assertInstanceOf(PolyglotException.class, failure.getCause()).isInternalError());
    }

    // From a task that has no context
    private void open(String name) {
        loop.queue(() -> loop.guarded(() -> function("open").executeVoid(name)));
    }

    // Once the call waits
    private CompletableFuture<String> call(@Nullable String context, String function, Object... arguments) throws Exception {
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i] instanceof CompletableFuture<?> stage) {
                arguments[i] = loop.submit(() -> loop.toPromise(stage)).get(20, TimeUnit.SECONDS);
            }
        }
        Supplier<CompletableFuture<CompletableFuture<String>>> call = () -> loop.submit(() -> loop.toCompletableFuture(function(function).execute(arguments), STRING));
        return (context == null ? call.get() : PropagatedContext.getOrEmpty().plus(new Carried(context)).propagate(call)).get(20, TimeUnit.SECONDS);
    }

    private Value function(String name) {
        return loop.importModule(MODULE).getMember(name);
    }

    record Carried(String name) implements PropagatedContextElement {
    }

    /** Overloads that differ in the type of the number they take. */
    public static final class Vectors {

        private Vectors() {
        }

        public static String of(float... values) {
            return "float";
        }

        public static String of(double... values) {
            return "double";
        }

        public static String of(byte... values) {
            return "byte";
        }
    }
}
