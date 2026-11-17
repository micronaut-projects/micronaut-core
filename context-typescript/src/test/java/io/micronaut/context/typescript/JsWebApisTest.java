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

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The web APIs an event loop defines where GraalJS has none.
 */
class JsWebApisTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean bean;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module("/app/platform.js", """
            export class Platform {
                events() {
                    const seen = [];
                    const target = new EventTarget();
                    const twice = (event) => seen.push("twice " + event.type + " " + (event.target === target));
                    target.addEventListener("ready", twice);
                    target.addEventListener("ready", twice);
                    target.addEventListener("ready", () => seen.push("once"), { once: true });
                    target.addEventListener("ready", { handleEvent: (event) => seen.push("object " + event.cancelable) });
                    class Named extends Event {
                        constructor(name) {
                            super("ready", { cancelable: true });
                            this.name = name;
                        }
                    }
                    const cancelled = !target.dispatchEvent(new Named("first"));
                    target.removeEventListener("ready", twice);
                    target.addEventListener("ready", (event) => event.preventDefault());
                    const prevented = !target.dispatchEvent(new Named("second"));
                    return JSON.stringify({ seen, cancelled, prevented });
                }

                async aborts() {
                    const seen = [];
                    const controller = new AbortController();
                    const target = new EventTarget();
                    target.addEventListener("tick", () => seen.push("tick"), { signal: controller.signal });
                    controller.signal.addEventListener("abort", () => seen.push("listener"));
                    controller.signal.onabort = () => seen.push("onabort");
                    target.dispatchEvent(new Event("tick"));
                    controller.abort();
                    controller.abort();
                    target.dispatchEvent(new Event("tick"));
                    seen.push(controller.signal.aborted + " " + controller.signal.reason.name + " " + (controller.signal.reason instanceof Error));
                    try {
                        controller.signal.throwIfAborted();
                    } catch (reason) {
                        seen.push("thrown " + (reason === controller.signal.reason));
                    }
                    seen.push(AbortSignal.abort("stop").reason);
                    const late = AbortSignal.timeout(5);
                    await new Promise((resolve) => late.addEventListener("abort", resolve));
                    seen.push(late.reason.name);
                    return JSON.stringify(seen);
                }

                async clock() {
                    const before = performance.now();
                    await new Promise((resolve) => setTimeout(resolve, 20));
                    const after = performance.now();
                    return JSON.stringify({
                        passed: after - before >= 15 && after - before < 5000,
                        fractions: !Number.isInteger(after) || !Number.isInteger(before),
                        origin: Math.abs(performance.timeOrigin + after - Date.now()) < 1000
                    });
                }

                text() {
                    const encoded = new TextEncoder().encode("gr\\u00fc\\u00dfe \\u20ac");
                    const decoder = new TextDecoder();
                    let unknown;
                    try {
                        new TextDecoder("latin1");
                    } catch (e) {
                        unknown = e instanceof RangeError;
                    }
                    return JSON.stringify({
                        array: encoded instanceof Uint8Array,
                        bytes: Array.from(encoded),
                        decoded: decoder.decode(encoded),
                        view: decoder.decode(new DataView(encoded.buffer, 0, 2)),
                        buffer: decoder.decode(encoded.buffer.slice(0, 2)),
                        empty: decoder.decode(),
                        encoding: new TextEncoder().encoding + " " + decoder.encoding,
                        unknown
                    });
                }
            }
            """);
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
        bean = new JsBean(group, "/app/platform.js", "Platform");
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void eventsReachTheirListeners() {
        assertEquals("{\"seen\":[\"twice ready true\",\"once\",\"object true\",\"object true\"],\"cancelled\":false,\"prevented\":true}",
            bean.call("events", STRING));
    }

    @Test
    void anAbortIsToldOnceToWhoeverListens() throws Exception {
        assertEquals("[\"tick\",\"onabort\",\"listener\",\"true AbortError true\",\"thrown true\",\"stop\",\"TimeoutError\"]",
            bean.callAsync("aborts", STRING).get(10, TimeUnit.SECONDS));
    }

    @Test
    void aSecondContextOfALoopHasItsTimersAndNothingOfTheApplication() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        // the application's context has a variable; the second context is created beside it, on the loop
        String seen = loop.submit(() -> {
            loop.importModule("/app/platform.js");
            org.graalvm.polyglot.Context second = loop.newContext(builder -> { });
            Value later = second.eval("js", """
                (async () => {
                    globalThis.mine = "second";
                    await new Promise((resolve) => setTimeout(resolve, 10));
                    const signal = AbortSignal.timeout(5);
                    await new Promise((resolve) => signal.addEventListener("abort", resolve));
                    return typeof Platform + " " + signal.reason.name + " " + (performance.now() > 0);
                })()
                """);
            return loop.toCompletableFuture(later, STRING);
        }).thenCompose(java.util.function.Function.identity()).get(10, TimeUnit.SECONDS);

        // a promise of the second context is awaited on the loop's timers, and the two contexts share no global
        assertEquals("undefined TimeoutError true", seen);
        assertEquals("undefined", loop.submit(() -> loop.importModule("/app/platform.js").getContext().eval("js", "typeof mine").asString()).get(10, TimeUnit.SECONDS));
    }

    @Test
    void textIsEncodedAndDecodedAsUtf8() {
        assertEquals("{\"array\":true,\"bytes\":[103,114,195,188,195,159,101,32,226,130,172],\"decoded\":\"grüße €\","
            + "\"view\":\"gr\",\"buffer\":\"gr\",\"empty\":\"\",\"encoding\":\"utf-8 utf-8\",\"unknown\":true}", bean.call("text", STRING));
    }

    @Test
    void theClockOfPerformanceRunsWithFractions() throws Exception {
        String clock = bean.callAsync("clock", STRING).get(10, TimeUnit.SECONDS);
        assertTrue(clock.contains("\"passed\":true"), clock);
        assertTrue(clock.contains("\"fractions\":true"), clock);
        assertTrue(clock.contains("\"origin\":true"), clock);
    }
}
