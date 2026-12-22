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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A promise that is rejected and that nothing handles reaches the handler of uncaught errors, as what a timer throws
 * does, and one whose failure Java or JavaScript is told of does not.
 */
class JsUnhandledRejectionTest extends AbstractJsApiTest {

    private static final String MODULE = "/app/rejections.js";

    private final List<String> uncaught = new CopyOnWriteArrayList<>();
    private JsBean bean;

    @BeforeEach
    void module() {
        modules.module(MODULE, """
            import { Checked } from "micronaut";
            import { callbackify } from "node:util";

            const turn = () => new Promise((resolve) => setTimeout(resolve, 5));
            const fail = async (message) => {
                throw new Error(message);
            };
            let kept;

            export class Rejections {
                // what nothing handles, each in a way of its own
                rejected() {
                    Promise.reject(new Error("rejected"));
                    return "returned";
                }
                notAwaited() {
                    fail("not awaited");
                    return "returned";
                }
                derived() {
                    fail("derived").then(() => "never");
                    return "returned";
                }
                microtask() {
                    queueMicrotask(() => {
                        throw new Error("microtask");
                    });
                    return "returned";
                }
                callback() {
                    callbackify(async () => 1)(() => {
                        throw new Error("callback");
                    });
                    return "returned";
                }
                timer() {
                    setTimeout(() => fail("timer"), 1);
                    return "returned";
                }
                closing() {
                    new WritableStream({ close: () => fail("closing") }).getWriter().close();
                    return "returned";
                }
                javaStage(stage) {
                    stage.then((value) => value);
                    return "returned";
                }
                async afterAnAwait() {
                    await turn();
                    fail("after an await");
                    return "returned";
                }

                // what is handled
                async fails() {
                    throw new Error("told");
                }
                async failsLater() {
                    await turn();
                    throw new Error("told later");
                }
                async *items() {
                    yield "first";
                    throw new Error("told as an item");
                }
                handler() {
                    return async () => fail("told by the function");
                }
                async handles(stage) {
                    const seen = [];
                    const note = (e) => seen.push(typeof e.getMessage === "function" ? String(e.getMessage()) : e.message);
                    fail("caught").catch(note);
                    fail("then").then(undefined, note);
                    try {
                        await fail("awaited");
                    } catch (e) {
                        note(e);
                    }
                    try {
                        await Promise.all([fail("one of all"), fail("another of all")]);
                    } catch (e) {
                        note(e);
                    }
                    await Promise.allSettled([fail("settled")]);
                    await Promise.any([fail("any"), Promise.resolve(1)]);
                    try {
                        await stage;
                    } catch (e) {
                        note(e);
                    }
                    for (const [name, load] of [["import", () => import("/app/missing.js")], ["generator", async () => {
                        for await (const item of this.items()) {
                            seen.push(item);
                        }
                    }]]) {
                        try {
                            await load();
                        } catch (e) {
                            seen.push(name);
                        }
                    }
                    await turn();
                    return seen.join();
                }

                // the check of the second argument fails the call while that of the first is under way
                async checked(first, second) {
                    return "called";
                }

                // handled in a later turn, when it has been reported
                async handledLater() {
                    kept = fail("handled later");
                    await turn();
                    return kept.catch((e) => e.message);
                }

                async turn() {
                    await turn();
                    return "turned";
                }
                graal() {
                    return [typeof Graal.setUnhandledPromiseRejectionHandler, Object.keys(Graal).join(), typeof Graal.versionGraalVM,
                        JSON.stringify({ ...Object.getOwnPropertyDescriptor(globalThis, "Graal"), value: null })].join(" ");
                }
                notAFunction() {
                    try {
                        queueMicrotask("text");
                        return "accepted";
                    } catch (e) {
                        return e.name;
                    }
                }
            }
            const issues = [{ message: "refused" }];
            Checked({ "~standard": { validate: async () => ({ issues }) } })(Rejections.prototype, "checked", 0);
            Checked({ "~standard": { validate: () => ({ issues }) } })(Rejections.prototype, "checked", 1);
            """);
        bean = new JsBean(group, MODULE, "Rejections");
        group.loops().get(0).onUncaughtError(error -> uncaught.add(error.getMessage()));
    }

    // lets the loop run what it was left to do
    private void turn() throws Exception {
        assertEquals("turned", bean.callAsync("turn", STRING).get(10, TimeUnit.SECONDS));
    }

    @ParameterizedTest
    @ValueSource(strings = {"rejected", "not awaited", "derived", "microtask", "callback", "timer", "closing", "after an await"})
    void aFailureThatNothingHandlesIsReportedOnce(String failure) throws Exception {
        StringBuilder method = new StringBuilder();
        for (String word : failure.split(" ")) {
            method.append(method.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        // the build says of a method whether it returns a promise, and either way the call itself does not fail
        String returned = failure.equals("after an await") ? bean.callAsync(method.toString(), STRING).get(10, TimeUnit.SECONDS)
            : bean.call(method.toString(), STRING);
        assertEquals("returned", returned);
        turn();
        turn();

        assertEquals(List.of("Error: " + failure), uncaught);
    }

    @Test
    void aFailureOfAJavaStageThatNothingHandlesIsReported() throws Exception {
        CompletableFuture<String> stage = new CompletableFuture<>();
        assertEquals("returned", bean.call("javaStage", STRING, stage));
        turn();
        assertEquals(List.of(), uncaught);

        stage.completeExceptionally(new IllegalStateException("of Java"));
        turn();

        // the exception itself
        assertEquals(List.of("of Java"), uncaught);
    }

    @Test
    void aFailureThatJavaIsToldOfIsNotReported() throws Exception {
        for (int i = 0; i < 20; i++) {
            assertEquals("Error: told", failure(bean.callAsync("fails", STRING)));
            assertEquals("Error: told later", failure(bean.callAsync("failsLater", STRING)));
            assertEquals("Error: told", failure(bean.callOnEveryLoopAsync("fails", new Object[0])));
            assertEquals("Error: told", failure(Flux.from(bean.callPublisher("fails", STRING)).collectList().toFuture()));
            assertEquals("Error: told later", failure(Flux.from(bean.callPublisher("failsLater", STRING)).collectList().toFuture()));
            assertEquals("Error: told as an item", failure(Flux.from(bean.callPublisher("items", STRING)).collectList().toFuture()));
        }
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aFailureOfAMethodCalledAsTheBeanIsCreatedIsNotReported() throws Exception {
        // as a @PostConstruct method is called: whoever creates the bean is told, and where that is an event loop, which
        // does not wait, the run time logs the failure with the name of the method
        for (String method : List.of("fails", "failsLater")) {
            RuntimeException failure = assertThrows(RuntimeException.class, () -> bean.callDuringCreation(method, new Object[0]));
            assertEquals(method.equals("fails") ? "Error: told" : "Error: told later", failure.getMessage());
            group.loops().get(0).submit(() -> {
                bean.callDuringCreation(method, new Object[0]);
                return null;
            }).get(10, TimeUnit.SECONDS);
        }
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aFailureThatAPublisherIsSubscribedToForLaterIsNotReported() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        Publisher<String> publisher = loop.submit(() -> loop.toPublisher(bean.instance(loop).invokeMember("fails"), STRING)).get(10, TimeUnit.SECONDS);
        turn();

        assertEquals("Error: told", failure(Flux.from(publisher).collectList().toFuture()));
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aFailureOfAFunctionThatJavaCallsIsNotReported() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        Supplier<?> handler = loop.submit(() -> bean.instance(loop).invokeMember("handler").as(Supplier.class)).get(10, TimeUnit.SECONDS);

        assertEquals("Error: told by the function", failure((CompletableFuture<?>) handler.get()));
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aCheckThatIsUnderWayAsAnotherFailsTheCallIsNotReported() throws Exception {
        assertThrows(RuntimeException.class, () -> bean.callAsync("checked", STRING, "a", "b").join());
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aFailureThatJavaScriptHandlesIsNotReported() throws Exception {
        String handled = bean.callAsync("handles", STRING, CompletableFuture.failedFuture(new IllegalStateException("of Java"))).get(10, TimeUnit.SECONDS);
        assertEquals("caught,then,awaited,one of all,of Java,import,first,generator", handled);
        turn();

        assertEquals(List.of(), uncaught);
    }

    @Test
    void aFailureThatIsHandledInALaterTurnIsReportedOnce() throws Exception {
        assertEquals("handled later", bean.callAsync("handledLater", STRING).get(10, TimeUnit.SECONDS));
        turn();

        assertEquals(List.of("Error: handled later"), uncaught);
    }

    @Test
    void aFailureOfAWorkerAndOfASecondContextIsReported() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        loop.submit(() -> {
            Context second = loop.newContext(builder -> { });
            second.eval("js", "Promise.reject(new Error('second context')); Promise.reject(new Error('handled')).catch(() => {})");
            return null;
        }).get(10, TimeUnit.SECONDS);
        turn();
        assertEquals(List.of("Error: second context"), uncaught);

        ExecutorService io = Executors.newFixedThreadPool(2);
        try {
            group.workers(name -> io, 1);
            JsBean blocking = new JsBean(group, MODULE, "Rejections").executedOn("io", "rejected", "fails", "turn");
            // the worker is created by the first call
            assertEquals("turned", io.submit(() -> blocking.callAsync("turn", STRING)).get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS));
            uncaught.clear();
            group.startedWorkers().get(0).onUncaughtError(error -> uncaught.add("worker " + error.getMessage()));

            assertEquals("returned", io.submit(() -> blocking.call("rejected", STRING)).get(10, TimeUnit.SECONDS));
            assertEquals("Error: told", failure(io.submit(() -> blocking.callAsync("fails", STRING)).get(10, TimeUnit.SECONDS)));
            assertEquals("turned", io.submit(() -> blocking.callAsync("turn", STRING)).get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS));

            assertEquals(List.of("worker Error: rejected"), uncaught);
        } finally {
            io.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setTimeout(next, 1)", "setImmediate(next)"})
    void aFailureIsReportedBeforeWhatTheTaskLeftForLaterRuns(String later) throws Exception {
        // the timer is due by the time the task ends, however fast the machine is
        String task = "(() => { const next = () => { throw new Error('next'); }; Promise.reject(new Error('rejected')); " + later
            + "; const end = Date.now() + 20; while (Date.now() < end); })()";
        ExecutorService io = Executors.newFixedThreadPool(2);
        try {
            for (JsEventLoop loop : everyKindOfLoop(io)) {
                BlockingQueue<String> reported = new LinkedBlockingQueue<>();
                loop.onUncaughtError(error -> reported.add(error.getMessage()));
                loop.submit(() -> {
                    loop.context().eval("js", task);
                    return null;
                }).get(10, TimeUnit.SECONDS);

                assertEquals("Error: rejected", reported.poll(10, TimeUnit.SECONDS));
                assertEquals("Error: next", reported.poll(10, TimeUnit.SECONDS));
            }
        } finally {
            io.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"setTimeout", "setInterval"})
    void aTimerThatIsClearedAsAFailureIsReportedDoesNotRun(String start) throws Exception {
        String task = "var due = " + start + "(() => { throw new Error('cleared'); }, 1); Promise.reject(new Error('rejected')); "
            + "setTimeout(() => { throw new Error('last'); }, 60); { const end = Date.now() + 20; while (Date.now() < end); }";
        ExecutorService io = Executors.newFixedThreadPool(2);
        try {
            for (JsEventLoop loop : everyKindOfLoop(io)) {
                BlockingQueue<String> reported = new LinkedBlockingQueue<>();
                loop.onUncaughtError(error -> {
                    reported.add(error.getMessage());
                    loop.context().eval("js", "clearTimeout(due)");
                });
                loop.submit(() -> {
                    loop.context().eval("js", task);
                    return null;
                }).get(10, TimeUnit.SECONDS);

                assertEquals("Error: rejected", reported.poll(10, TimeUnit.SECONDS));
                assertEquals("Error: last", reported.poll(10, TimeUnit.SECONDS));
            }
        } finally {
            io.shutdownNow();
        }
    }

    // A loop of each kind: each has an executor of its own, which orders its tasks in its own way
    private List<JsEventLoop> everyKindOfLoop(ExecutorService io) throws Exception {
        group.workers(name -> io, 1);
        JsBean blocking = new JsBean(group, MODULE, "Rejections").executedOn("io", "turn");
        // the worker is created by the first call
        assertEquals("turned", io.submit(() -> blocking.callAsync("turn", STRING)).get(10, TimeUnit.SECONDS).get(10, TimeUnit.SECONDS));
        return List.of(group.loops().get(0), group.isolated("rejections"), group.startedWorkers().get(0));
    }

    @Test
    void aLoopThatClosesInTheSameTaskReportsNothingMore() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        // an engine gives its contexts one access to Java, and this one is not that of the group
        try (Engine own = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()) {
            JsEventLoop loop = JsEventLoop.create(own, executor, modules);
            loop.onUncaughtError(error -> uncaught.add(String.valueOf(error)));
            loop.submit(() -> {
                loop.context().eval("js", "Promise.reject(new Error('as it closes'))");
                loop.close();
                return null;
            }).get(10, TimeUnit.SECONDS);
            executor.submit(() -> { }).get(10, TimeUnit.SECONDS);

            assertEquals(List.of(), uncaught);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void theObjectOfTheEngineIsWhatItIsWithoutTheOption() {
        String withoutTheOption;
        try (Context plain = Context.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()) {
            withoutTheOption = plain.eval("js", "['undefined', Object.keys(Graal).join(), typeof Graal.versionGraalVM, "
                + "JSON.stringify({ ...Object.getOwnPropertyDescriptor(globalThis, 'Graal'), value: null })].join(' ')").asString();
        }
        assertEquals(withoutTheOption, bean.call("graal", STRING));
        assertEquals("TypeError", bean.call("notAFunction", STRING));
    }

    private static String failure(CompletableFuture<?> future) {
        return assertThrows(ExecutionException.class, () -> future.get(10, TimeUnit.SECONDS)).getCause().getMessage();
    }
}
