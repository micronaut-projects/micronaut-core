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
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.ThreadPropagatedContextElement;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The propagated context of a call is the one its method continues with after an {@code await}: what the method waits
 * for is settled later, by a task of the loop that runs with the context the method was called with.
 */
class JsPropagatedContextTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final String MODULE = "/app/flows.js";
    private static final String SOURCE = """
        const check = (probe, expected, bad, step) => {
            const found = probe.current();
            if (found !== expected) {
                bad.push(step + " saw " + found);
            }
        };
        const sleep = (millis) => new Promise((resolve) => setTimeout(resolve, millis));
        const nested = async (probe, expected, bad) => {
            await null;
            check(probe, expected, bad, "a nested function");
            await probe.promise(1);
            check(probe, expected, bad, "a nested function after a stage");
            return 1;
        };

        export const awaits = async (probe, expected) => {
            const bad = [];
            const step = (name) => check(probe, expected, bad, name);
            step("the call");
            await null;
            step("a value");
            await Promise.resolve(1);
            step("a settled promise");
            await nested(probe, expected, bad);
            step("an async function");
            await probe.promise(2);
            step("the promise of a stage");
            await probe.stage(2);
            step("a stage");
            await probe.stage(0);
            step("a stage that is complete");
            await probe.publisher(2);
            step("the promise of a publisher");
            await probe.mono(2);
            step("a publisher");
            await sleep(2);
            step("a timer");
            await new Promise((resolve) => setImmediate(resolve));
            step("an immediate");
            await new Promise((resolve) => queueMicrotask(resolve));
            step("a microtask");
            await Promise.all([probe.stage(1), sleep(2), nested(probe, expected, bad)]);
            step("all of several");
            await probe.stage(1).then((value) => {
                step("a function given to then");
                return value;
            });
            step("what then returned");
            try {
                await probe.failing(1);
                bad.push("the stage did not fail");
            } catch (e) {
                step("a rejection");
            }
            try {
                await sleep(1);
            } finally {
                step("a finally block");
            }
            return bad.join("; ");
        };

        // what each publisher of Reactor finds in its context, and the generator itself, turn by turn
        export async function* transacted(probe) {
            yield "awaits " + await probe.inReactor();
            await null;
            yield "runs " + probe.current();
            await probe.stage(1);
            yield "awaits later " + await probe.inReactor();
            for await (const found of probe.inReactor()) {
                yield "iterates " + found;
            }
            yield* probe.inReactor();
        }

        export const rounds = async (probe, expected, seed) => {
            const bad = [];
            for (let i = 0; i < 6; i++) {
                await probe.stage((seed * 7 + i * 3) % 4);
                check(probe, expected, bad, "stage " + i);
                await sleep(1 + (seed + i) % 3);
                check(probe, expected, bad, "timer " + i);
                await nested(probe, expected, bad);
                check(probe, expected, bad, "function " + i);
                await probe.mono((seed + i) % 2);
                check(probe, expected, bad, "publisher " + i);
                await Promise.resolve(i);
                check(probe, expected, bad, "promise " + i);
            }
            return bad.join("; ");
        };

        export const iterates = async (probe, expected) => {
            const bad = [];
            for await (const item of probe.flux(4)) {
                check(probe, expected, bad, "item " + item);
                await null;
                check(probe, expected, bad, "after item " + item);
            }
            check(probe, expected, bad, "after the loop");
            return bad.join("; ");
        };

        export const blocks = async (probe, expected) => {
            const bad = [];
            const there = await probe.blocking();
            if (there !== expected) {
                bad.push("the blocking call saw " + there);
            }
            check(probe, expected, bad, "after the blocking call");
            return bad.join("; ");
        };

        export const fetches = async (probe, expected) => {
            const bad = [];
            const response = await fetch("http://localhost/data");
            check(probe, expected, bad, "after fetch");
            const text = await response.text();
            check(probe, expected, bad, "after the body");
            if (text !== "data") {
                bad.push("the body was " + text);
            }
            return bad.join("; ");
        };

        export const ticks = (probe) => new Promise((resolve) => {
            const seen = [];
            const timer = setInterval(() => {
                seen.push(probe.current());
                if (seen.length === 3) {
                    clearInterval(timer);
                    resolve(seen.join(","));
                }
            }, 1);
        });

        export const generates = async function* (probe) {
            yield probe.current();
            await probe.stage(1);
            yield probe.current();
            await sleep(1);
            yield probe.current();
        };

        export const settled = async (probe) => {
            await probe.stage(1);
            return "done";
        };

        export const nests = async (probe, first) => {
            const seen = [];
            await probe.within("inner", async () => {
                seen.push(probe.current());
                await first(probe);
                seen.push(probe.current());
                await probe.promise(1);
                seen.push(probe.current());
            });
            seen.push(probe.current());
            return seen.join(",");
        };
        export const aValue = (probe) => null;
        export const aPromiseOfJava = (probe) => probe.promise(1);

        let shared = null;
        export const shares = async (probe) => {
            shared ??= probe.promise(30);
            await shared;
            return probe.current();
        };
        """;

    private Engine engine;
    private EventLoopGroup threads;
    private JsEventLoopGroup group;
    private JsEventLoop loop;
    private ProxyObject probe;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        threads = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        group = JsEventLoopGroup.create(engine, List.of(threads.next()), modules, JsEventLoop.hostAccess(List.of()), null);
        loop = group.first();
        probe = probe(loop, Runnable::run);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        threads.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void aMethodContinuesWithItsContextAfterWhatItAwaits() throws Exception {
        assertEquals("", call("acme", "awaits", probe, "acme").get(20, TimeUnit.SECONDS));
    }

    @Test
    void aMethodCalledWithoutAContextContinuesWithoutOne() throws Exception {
        assertEquals("", call(null, "awaits", probe, "none").get(20, TimeUnit.SECONDS));
    }

    @Test
    void theContextOfTheThreadThatCompletesAStageIsNotThatOfWhatAwaitsIt() throws Exception {
        // the stages are completed by a thread that propagates a context of its own, as a client's thread may
        Executor elsewhere = task -> PropagatedContext.getOrEmpty().plus(new Carried("elsewhere")).propagate(task);
        ProxyObject completedElsewhere = probe(loop, elsewhere);

        assertEquals("", call(null, "awaits", completedElsewhere, "none").get(20, TimeUnit.SECONDS));
        assertEquals("", call("acme", "awaits", completedElsewhere, "acme").get(20, TimeUnit.SECONDS));
    }

    @Test
    void callsThatInterleaveOnOneLoopEachContinueWithTheirOwnContext() throws Exception {
        Map<String, CompletableFuture<String>> calls = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            // every fourth call has no context, and must not be given that of another
            String name = i % 4 == 3 ? null : "call " + i;
            calls.put(name == null ? "none " + i : name, call(name, "rounds", probe, name == null ? "none" : name, i));
        }
        for (Map.Entry<String, CompletableFuture<String>> call : calls.entrySet()) {
            assertEquals("", call.getValue().get(30, TimeUnit.SECONDS), call.getKey());
        }
    }

    @Test
    void aCallMadeOnTheThreadOfTheLoopContinuesWithItsContext() throws Exception {
        // as the server calls a controller: on the loop's thread, inside the context of the request
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String name = "request " + i;
            int seed = i;
            calls.add(loop.submit(() -> PropagatedContext.getOrEmpty().plus(new Carried(name)).propagate(
                () -> loop.toCompletableFuture(function("rounds").execute(probe, name, seed), STRING))).thenCompose(future -> future));
        }
        for (CompletableFuture<String> call : calls) {
            assertEquals("", call.get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void whatJavaDoesWithTheResultRunsWithTheContextOfTheCall() throws Exception {
        CompletableFuture<String> after = PropagatedContext.getOrEmpty().plus(new Carried("acme")).propagate(
            () -> loop.submit(() -> loop.toCompletableFuture(function("settled").execute(probe), STRING).thenApply(done -> current()))
                .thenCompose(future -> future));

        assertEquals("acme", after.get(20, TimeUnit.SECONDS));
    }

    @Test
    void anItemOfAPublisherIsIteratedWithTheContextOfTheCall() throws Exception {
        assertEquals("", call("acme", "iterates", probe, "acme").get(20, TimeUnit.SECONDS));
        assertEquals("", call(null, "iterates", probe, "none").get(20, TimeUnit.SECONDS));
    }

    @Test
    void aBlockingCallOfJavaRunsWithTheContextOfTheCall() throws Exception {
        assertEquals("", call("acme", "blocks", probe, "acme").get(20, TimeUnit.SECONDS));
        assertEquals("", call(null, "blocks", probe, "none").get(20, TimeUnit.SECONDS));
    }

    @Test
    void aMethodContinuesWithItsContextAfterFetch() throws Exception {
        group.httpClient(new AnsweringClient());

        CompletableFuture<String> first = call("acme", "fetches", probe, "acme");
        CompletableFuture<String> second = call("other", "fetches", probe, "other");
        CompletableFuture<String> none = call(null, "fetches", probe, "none");

        assertEquals("", first.get(20, TimeUnit.SECONDS));
        assertEquals("", second.get(20, TimeUnit.SECONDS));
        assertEquals("", none.get(20, TimeUnit.SECONDS));
    }

    @Test
    void aTimerThatRepeatsRunsWithTheContextOfWhatStartedIt() throws Exception {
        CompletableFuture<String> first = call("acme", "ticks", probe);
        CompletableFuture<String> second = call(null, "ticks", probe);

        assertEquals("acme,acme,acme", first.get(20, TimeUnit.SECONDS));
        assertEquals("none,none,none", second.get(20, TimeUnit.SECONDS));
    }

    @Test
    void anAsyncGeneratorRunsWithTheContextOfItsSubscriber() throws Exception {
        Publisher<String> publisher = loop.submit(() -> loop.toPublisher(function("generates").execute(probe), STRING)).get(20, TimeUnit.SECONDS);

        List<String> seen = PropagatedContext.getOrEmpty().plus(new Carried("acme")).propagate(
            () -> Flux.from(publisher).collectList().toFuture()).get(20, TimeUnit.SECONDS);

        assertEquals(List.of("acme", "acme", "acme"), seen);
    }

    // As Java has a reactive transaction: in the context of Reactor, which goes to what an operator subscribes to
    @Test
    void theContextOfReactorReachesAGeneratorAndWhatItSubscribesTo() throws Exception {
        Publisher<String> publisher = loop.submit(() -> loop.toPublisher(function("transacted").execute(probe), STRING)).get(20, TimeUnit.SECONDS);

        List<String> seen = Flux.from(publisher).contextWrite(context -> ReactorPropagation.addContextElement(context, new Carried("transaction")))
            .collectList().toFuture().get(20, TimeUnit.SECONDS);

        assertEquals(List.of("awaits transaction", "runs transaction", "awaits later transaction", "iterates transaction", "transaction"), seen);
    }

    @Test
    void aCallWithoutAContextGivesReactorNone() throws Exception {
        Publisher<String> publisher = loop.submit(() -> loop.toPublisher(function("transacted").execute(probe), STRING)).get(20, TimeUnit.SECONDS);

        List<String> seen = Flux.from(publisher).collectList().toFuture().get(20, TimeUnit.SECONDS);

        assertEquals(List.of("awaits none", "runs none", "awaits later none", "iterates none", "none"), seen);
    }

    // The limit the guide states: an await is no call of the run time, which so cannot tell the two calls apart. The
    // promise is settled once, by a task that has the context of the call that created it.
    @Test
    void whatAwaitsAPromiseOfAnotherCallContinuesWithTheContextOfThatCall() throws Exception {
        CompletableFuture<String> first = call("first", "shares", probe);
        CompletableFuture<String> second = call("second", "shares", probe);

        assertEquals("first", first.get(20, TimeUnit.SECONDS));
        assertEquals("first", second.get(20, TimeUnit.SECONDS));
    }

    // The other limit the guide states: the context follows the tasks of the loop, and not each function. A context
    // that Java propagates for one async function of a call is that of the function until its first await. After an
    // await of a value the function is back in the task of the call. After an await of Java, whose task has the context
    // of the function, what awaits the function continues in that task too.
    @Test
    void aContextPropagatedForOneFunctionOfACallIsNotKeptToItAcrossAnAwait() throws Exception {
        Value aValue = loop.submit(() -> function("aValue")).get(20, TimeUnit.SECONDS);
        Value aPromiseOfJava = loop.submit(() -> function("aPromiseOfJava")).get(20, TimeUnit.SECONDS);

        assertEquals("inner,outer,outer,outer", call("outer", "nests", probe, aValue).get(20, TimeUnit.SECONDS));
        assertEquals("inner,inner,inner,inner", call("outer", "nests", probe, aPromiseOfJava).get(20, TimeUnit.SECONDS));
    }

    // Calls a function of the module from this thread, which propagates the context or none
    private CompletableFuture<String> call(@Nullable String context, String function, Object... arguments) {
        Supplier<CompletableFuture<String>> carried = () -> loop.submit(() -> loop.toCompletableFuture(function(function).execute(arguments), STRING))
            .thenCompose(future -> future);
        return context == null ? carried.get() : PropagatedContext.getOrEmpty().plus(new Carried(context)).propagate(carried);
    }

    private Value function(String name) {
        return loop.importModule(MODULE).getMember(name);
    }

    // What the functions of the module call: Java that answers later from another thread, and what says which context
    // the calling thread has
    private static ProxyObject probe(JsEventLoop loop, Executor completing) {
        Map<String, Object> members = new LinkedHashMap<>();
        members.put("current", (ProxyExecutable) arguments -> current());
        members.put("stage", (ProxyExecutable) arguments -> later(arguments[0].asInt(), completing, false));
        members.put("failing", (ProxyExecutable) arguments -> later(arguments[0].asInt(), completing, true));
        members.put("promise", (ProxyExecutable) arguments -> loop.toPromise(later(arguments[0].asInt(), completing, false)));
        members.put("mono", (ProxyExecutable) arguments -> Mono.fromCompletionStage(later(arguments[0].asInt(), completing, false)));
        members.put("publisher", (ProxyExecutable) arguments -> loop.toPromise(Mono.fromCompletionStage(later(arguments[0].asInt(), completing, false))));
        members.put("flux", (ProxyExecutable) arguments -> Flux.range(0, arguments[0].asInt()).delayElements(Duration.ofMillis(1)));
        members.put("inReactor", (ProxyExecutable) arguments -> Mono.deferContextual(context ->
            Mono.just(ReactorPropagation.findContextElement(context, Carried.class).map(Carried::name).orElse("none"))));
        members.put("within", (ProxyExecutable) arguments -> PropagatedContext.getOrEmpty().plus(new Carried(arguments[0].asString()))
            .propagate(() -> arguments[1].execute()));
        members.put("blocking", (ProxyExecutable) arguments -> loop.blocking(JsPropagatedContextTest::current));
        return ProxyObject.fromMap(members);
    }

    // A stage that another thread completes after a delay, or that is complete already
    private static CompletableFuture<String> later(int millis, Executor completing, boolean fails) {
        CompletableFuture<String> stage = new CompletableFuture<>();
        Runnable complete = () -> completing.execute(() -> {
            if (fails) {
                stage.completeExceptionally(new IllegalStateException("failed"));
            } else {
                stage.complete("done");
            }
        });
        if (millis == 0) {
            complete.run();
        } else {
            CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS).execute(complete);
        }
        return stage;
    }

    // What the calling thread has of the context: the element, and what the element keeps for the thread
    private static String current() {
        String element = PropagatedContext.getOrEmpty().find(Carried.class).map(Carried::name).orElse("none");
        String thread = Objects.requireNonNullElse(Carried.THREAD.get(), "none");
        return element.equals(thread) ? element : element + " but the thread " + thread;
    }

    private record Carried(String name) implements ThreadPropagatedContextElement<String> {
        static final ThreadLocal<@Nullable String> THREAD = new ThreadLocal<>();

        @Override
        public @Nullable String updateThreadContext() {
            String before = THREAD.get();
            THREAD.set(name);
            return before;
        }

        @Override
        public void restoreThreadContext(@Nullable String oldState) {
            if (oldState == null) {
                THREAD.remove();
            } else {
                THREAD.set(oldState);
            }
        }
    }

    // A client whose thread tells the loop of the response, as that of the application does: with the context of the
    // call that fetched
    private static final class AnsweringClient implements JsHttpClient {
        private final Executor later = CompletableFuture.delayedExecutor(2, TimeUnit.MILLISECONDS);

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
            AtomicInteger pulls = new AtomicInteger();
            PropagatedContext context = JsPropagation.current();
            later.execute(() -> loop.resume(context, () -> listener.invokeMember("head", 200, "OK", ProxyArray.fromArray(), true)));
            return ProxyObject.fromMap(Map.of(
                "pull", (ProxyExecutable) arguments -> {
                    boolean first = pulls.getAndIncrement() == 0;
                    later.execute(() -> loop.resume(context, () -> {
                        if (first) {
                            listener.invokeMember("chunk", (Object) "data".getBytes(StandardCharsets.UTF_8));
                        } else {
                            listener.invokeMember("end");
                        }
                    }));
                    return null;
                },
                "cancel", (ProxyExecutable) arguments -> null));
        }
    }
}
