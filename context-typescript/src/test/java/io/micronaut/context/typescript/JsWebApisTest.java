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
import java.util.concurrent.CopyOnWriteArrayList;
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
    private JsModuleFileSystem modules;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        modules = new JsModuleFileSystem().module("/app/platform.js", """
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

                listenersThatThrow() {
                    const seen = [];
                    const target = new EventTarget();
                    target.addEventListener("tick", () => {
                        seen.push("first");
                        throw new Error("a listener failed");
                    }, { once: true });
                    target.addEventListener("tick", { handleEvent: "no function" });
                    target.addEventListener("tick", (event) => {
                        seen.push("last " + (event.target === target) + " " + (event.currentTarget === target));
                        event.preventDefault();
                    });
                    const tick = () => target.dispatchEvent(new Event("tick", { cancelable: true }));
                    const dispatched = [tick(), tick()];
                    const controller = new AbortController();
                    controller.signal.onabort = (event) => {
                        seen.push("onabort " + (event.target === controller.signal));
                        throw new Error("onabort failed");
                    };
                    controller.signal.addEventListener("abort", () => {
                        throw new TypeError("a listener of the signal failed");
                    });
                    const any = AbortSignal.any([controller.signal]);
                    controller.signal.addEventListener("abort", () => seen.push("listener"));
                    controller.abort("stop");
                    return JSON.stringify({ seen, dispatched, reasons: [controller.signal.reason, any.reason] });
                }

                stoppedEvents() {
                    const seen = [];
                    const target = new EventTarget();
                    const listen = (type, name, then, options) => target.addEventListener(type, (event) => {
                        seen.push(type + " " + name);
                        then?.(event);
                    }, options);
                    // stopped for other targets, of which there are none, and for the listeners that follow
                    listen("bubbles", 1, (event) => event.stopPropagation());
                    listen("bubbles", 2, (event) => seen.push(event.cancelBubble));
                    listen("assigned", 1, (event) => {
                        event.cancelBubble = false;
                        seen.push(event.cancelBubble);
                        event.cancelBubble = true;
                    });
                    listen("assigned", 2, (event) => seen.push(event.cancelBubble));
                    listen("stops", 1, (event) => {
                        event.stopImmediatePropagation();
                        seen.push(event.cancelBubble);
                    }, { once: true });
                    listen("stops", 2);
                    const stops = new Event("stops");
                    [new Event("bubbles"), new Event("assigned"), stops, stops].forEach((event) => target.dispatchEvent(event));
                    // one that is removed as the event is dispatched is not told, and one that is told once is told
                    // once, also where the listener before it dispatches another event
                    const removed = () => seen.push("removed");
                    let nested = false;
                    listen("nests", 1, () => {
                        target.removeEventListener("nests", removed);
                        if (!nested) {
                            nested = true;
                            target.dispatchEvent(new Event("nests"));
                        }
                    });
                    target.addEventListener("nests", removed);
                    listen("nests", "once", undefined, { once: true });
                    target.dispatchEvent(new Event("nests"));
                    return JSON.stringify(seen);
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

                base64() {
                    const refused = (run) => {
                        try {
                            run();
                            return "accepted";
                        } catch (e) {
                            return e.name;
                        }
                    };
                    const bytes = String.fromCharCode(0, 127, 128, 255);
                    return JSON.stringify({
                        encoded: [btoa(""), btoa("f"), btoa("fo"), btoa("foo"), btoa("foob"), btoa(bytes)],
                        decoded: [atob("Zm9vYg=="), atob("Zm9vYg"), atob(" Zm9v\\nYmFy "), atob(btoa(bytes)) === bytes],
                        wide: refused(() => btoa("\\u20ac")),
                        stray: refused(() => atob("Zm9v!")),
                        short: refused(() => atob("Zm9vY")),
                        padded: refused(() => atob("Zm9=v"))
                    });
                }

                urls() {
                    const refused = (run) => {
                        try {
                            run();
                            return "accepted";
                        } catch (e) {
                            return e.name;
                        }
                    };
                    const url = new URL("../d/./e?x=1 2#top", "HTTPS://User:pw@Example.COM:443/a/b/c");
                    url.searchParams.append("y", "z&w");
                    const params = new URLSearchParams("?a=1&b=%E2%82%AC&a=3+4");
                    params.sort();
                    return JSON.stringify({
                        href: url.href,
                        parts: [url.protocol, url.username, url.password, url.host, url.port, url.pathname, url.search, url.hash, url.origin],
                        query: url.searchParams.get("x") + "|" + url.searchParams.get("y"),
                        host: new URL("http://münchen.de/straße").href,
                        address: new URL("http://0x7f.1:8080/").host,
                        file: new URL("file:///C:/a/../b").pathname,
                        opaque: new URL("mailto:someone@example.com").pathname,
                        params: [params.toString(), params.getAll("a"), params.get("b"), params.size, [...params.keys()]],
                        json: JSON.stringify({ at: new URL("https://a/b") }),
                        relative: refused(() => new URL("/no/base")),
                        port: refused(() => new URL("http://a:99999/")),
                        checks: [URL.canParse("x", "https://a/"), URL.parse("not a url")]
                    });
                }

                cloned(java) {
                    const refused = (run) => {
                        try {
                            run();
                            return "accepted";
                        } catch (e) {
                            return e.name + " " + (e instanceof DOMException);
                        }
                    };
                    class Point {
                        constructor(x) {
                            this.x = x;
                        }
                    }
                    const shared = { name: "shared" };
                    const original = {
                        when: new Date(86400000),
                        pattern: /a+b/gi,
                        bytes: new Uint8Array([1, 2, 3]).subarray(1),
                        map: new Map([["key", shared]]),
                        set: new Set([shared, 7n]),
                        boxed: Object("text"),
                        error: new RangeError("too far", { cause: shared }),
                        point: new Point(3),
                        sparse: [1, , 3],
                        nothing: undefined,
                        shared
                    };
                    original.self = original;
                    const copy = structuredClone(original);
                    copy.bytes[0] = 9;
                    return JSON.stringify({
                        fresh: copy !== original && copy.shared !== shared,
                        cycle: copy.self === copy,
                        sharedStaysShared: copy.map.get("key") === copy.shared && copy.set.has(copy.shared),
                        when: copy.when instanceof Date && copy.when.getTime() === 86400000,
                        pattern: copy.pattern instanceof RegExp && copy.pattern.source + " " + copy.pattern.flags,
                        bytes: Array.from(copy.bytes) + " " + original.bytes[0] + " " + copy.bytes.buffer.byteLength,
                        bigint: copy.set.has(7n),
                        boxed: typeof copy.boxed + " " + copy.boxed.valueOf(),
                        error: copy.error instanceof RangeError && copy.error.message + " " + (copy.error.cause === copy.shared),
                        point: Object.getPrototypeOf(copy.point) === Object.prototype && copy.point.x,
                        sparse: copy.sparse.length + " " + (1 in copy.sparse),
                        nothing: Object.hasOwn(copy, "nothing"),
                        primitive: structuredClone("plain"),
                        fn: refused(() => structuredClone({ run() {} })),
                        symbol: refused(() => structuredClone(Symbol("s"))),
                        java: refused(() => structuredClone({ java })),
                        transfer: refused(() => structuredClone(new ArrayBuffer(1), { transfer: [new ArrayBuffer(1)] }))
                    });
                }

                clonedMembers() {
                    const data = JSON.parse('{"__proto__":{"admin":true},"list":[{"__proto__":null,"a":1}],"toString":"text"}');
                    const copy = structuredClone(data);
                    return JSON.stringify({
                        same: JSON.stringify(copy) === JSON.stringify(data),
                        own: [Object.hasOwn(copy, "__proto__"), Object.hasOwn(copy.list[0], "__proto__")],
                        prototypes: [copy, copy.list[0]].map((object) => Object.getPrototypeOf(object) === Object.prototype),
                        inherited: String(copy.admin),
                        member: Object.getOwnPropertyDescriptor(copy, "toString")
                    });
                }

                headers() {
                    const refused = (run) => {
                        try {
                            run();
                            return "accepted";
                        } catch (e) {
                            return e.name;
                        }
                    };
                    const headers = new Headers({ "Content-Type": " text/plain\\t", "X-B": "1" });
                    headers.append("x-b", "2");
                    headers.append("Set-Cookie", "a=1");
                    headers.append("set-cookie", "b=2");
                    headers.append("Accept", "*/*");
                    const order = [];
                    headers.forEach((value, name, self) => order.push(name + "=" + value + " " + (self === headers)));
                    const copy = new Headers(headers);
                    copy.set("X-B", "3");
                    copy.delete("accept");
                    const pairs = new Headers([["a", "1"], ["A", "2"]]);
                    const live = new Headers({ a: "1", c: "3" });
                    const seen = [];
                    for (const [name] of live) {
                        seen.push(name);
                        if (name === "a") {
                            live.append("b", "2");
                        }
                    }
                    return JSON.stringify({
                        get: [headers.get("CONTENT-TYPE"), headers.get("x-b"), headers.get("set-cookie"), headers.get("none")],
                        has: [headers.has("Accept"), headers.has("none")],
                        cookies: headers.getSetCookie(),
                        order,
                        entries: [...headers],
                        keys: [...headers.keys()],
                        values: [...headers.values()],
                        copy: [...copy],
                        original: headers.get("x-b"),
                        pairs: [...pairs],
                        live: seen,
                        tag: [Object.prototype.toString.call(headers), Object.prototype.toString.call(headers.entries())],
                        empty: [...new Headers()].length,
                        name: refused(() => headers.get("a b")),
                        value: refused(() => headers.set("a", "x\\ny")),
                        nul: refused(() => headers.append("a", "x\\0y")),
                        wide: refused(() => headers.set("a", "€")),
                        pair: refused(() => new Headers([["a"]])),
                        none: refused(() => new Headers(null)),
                        text: refused(() => new Headers("a: b"))
                    });
                }

                fetchType() {
                    return typeof fetch;
                }

                randoms() {
                    const refused = (run) => {
                        try {
                            run();
                            return "accepted";
                        } catch (e) {
                            return e.name + " " + (e instanceof DOMException);
                        }
                    };
                    const bytes = new Uint8Array(4096);
                    const same = crypto.getRandomValues(bytes) === bytes;
                    // a view of part of a buffer is filled where it is, and nothing around it
                    const buffer = new ArrayBuffer(16);
                    const words = new Uint32Array(buffer, 4, 2);
                    crypto.getRandomValues(words);
                    const outside = new Uint8Array(buffer);
                    const big = crypto.getRandomValues(new BigInt64Array(2));
                    const uuids = new Set(Array.from({ length: 100 }, () => crypto.randomUUID()));
                    return JSON.stringify({
                        same,
                        spread: new Set(bytes).size > 200,
                        around: outside.slice(0, 4).every((b) => b === 0) && outside.slice(12).every((b) => b === 0) && words.some((w) => w !== 0),
                        big: typeof big[0],
                        uuid: [...uuids].every((uuid) => /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(uuid)) && uuids.size,
                        floats: refused(() => crypto.getRandomValues(new Float64Array(1))),
                        plain: refused(() => crypto.getRandomValues([1, 2])),
                        large: refused(() => crypto.getRandomValues(new Uint8Array(65537))),
                        subtle: typeof crypto.subtle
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
    void whatAListenerThrowsIsReportedAndTheOthersAreTold() throws Exception {
        List<String> uncaught = new CopyOnWriteArrayList<>();
        group.loops().get(0).onUncaughtError(error -> uncaught.add(error.getMessage()));

        // neither dispatchEvent nor abort throws what a listener does
        assertEquals("{\"seen\":[\"first\",\"last true true\",\"last true true\",\"onabort true\",\"listener\"],\"dispatched\":[false,false],"
            + "\"reasons\":[\"stop\",\"stop\"]}", bean.call("listenersThatThrow", STRING));
        assertEquals(5, uncaught.size(), uncaught.toString());
        assertEquals("Error: a listener failed", uncaught.get(0));
        assertTrue(uncaught.get(1).startsWith("TypeError: ") && uncaught.get(2).equals(uncaught.get(1)), uncaught.toString());
        assertEquals(List.of("Error: onabort failed", "TypeError: a listener of the signal failed"), uncaught.subList(3, 5));
    }

    @Test
    void anEventThatIsStoppedGoesToNoFurtherListener() {
        assertEquals("[\"bubbles 1\",\"bubbles 2\",true,\"assigned 1\",false,\"assigned 2\",true,\"stops 1\",true,\"stops 2\","
            + "\"nests 1\",\"nests 1\",\"nests once\"]", bean.call("stoppedEvents", STRING));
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
    void base64IsEncodedAndDecodedAsABrowserDoes() {
        assertEquals("{\"encoded\":[\"\",\"Zg==\",\"Zm8=\",\"Zm9v\",\"Zm9vYg==\",\"AH+A/w==\"],"
            + "\"decoded\":[\"foob\",\"foob\",\"foobar\",true],\"wide\":\"InvalidCharacterError\","
            + "\"stray\":\"InvalidCharacterError\",\"short\":\"InvalidCharacterError\",\"padded\":\"InvalidCharacterError\"}",
            bean.call("base64", STRING));
    }

    @Test
    void aStructuredCloneCopiesAsABrowserDoes() {
        assertEquals("{\"fresh\":true,\"cycle\":true,\"sharedStaysShared\":true,\"when\":true,\"pattern\":\"a+b gi\","
            + "\"bytes\":\"9,3 2 3\",\"bigint\":true,\"boxed\":\"object text\",\"error\":\"too far true\",\"point\":3,"
            + "\"sparse\":\"3 false\",\"nothing\":true,\"primitive\":\"plain\",\"fn\":\"DataCloneError true\","
            + "\"symbol\":\"DataCloneError true\",\"java\":\"DataCloneError true\",\"transfer\":\"DataCloneError true\"}",
            bean.call("cloned", STRING, new StringBuilder("java")));
    }

    @Test
    void aStructuredCloneHasEveryMemberOfItsOwn() {
        // a member named __proto__ is a member of the copy too, whose prototype stays that of an object
        assertEquals("{\"same\":true,\"own\":[true,true],\"prototypes\":[true,true],\"inherited\":\"undefined\","
            + "\"member\":{\"value\":\"text\",\"writable\":true,\"enumerable\":true,\"configurable\":true}}",
            bean.call("clonedMembers", STRING));
    }

    @Test
    void aUrlIsParsedAsTheStandardHasIt() {
        assertEquals("{\"href\":\"https://User:pw@example.com/a/d/e?x=1+2&y=z%26w#top\",\"parts\":[\"https:\",\"User\",\"pw\",\"example.com\",\"\","
            + "\"/a/d/e\",\"?x=1+2&y=z%26w\",\"#top\",\"https://example.com\"],\"query\":\"1 2|z&w\","
            + "\"host\":\"http://xn--mnchen-3ya.de/stra%C3%9Fe\",\"address\":\"127.0.0.1:8080\",\"file\":\"/C:/b\","
            + "\"opaque\":\"someone@example.com\",\"params\":[\"a=1&a=3+4&b=%E2%82%AC\",[\"1\",\"3 4\"],\"€\",3,[\"a\",\"a\",\"b\"]],"
            + "\"json\":\"{\\\"at\\\":\\\"https://a/b\\\"}\",\"relative\":\"TypeError\",\"port\":\"TypeError\",\"checks\":[true,null]}",
            bean.call("urls", STRING));
    }

    @Test
    void headersAreKeptAsTheFetchStandardKeepsThem() {
        assertEquals("{\"get\":[\"text/plain\",\"1, 2\",\"a=1, b=2\",null],\"has\":[true,false],\"cookies\":[\"a=1\",\"b=2\"],"
            + "\"order\":[\"accept=*/* true\",\"content-type=text/plain true\",\"set-cookie=a=1 true\",\"set-cookie=b=2 true\",\"x-b=1, 2 true\"],"
            + "\"entries\":[[\"accept\",\"*/*\"],[\"content-type\",\"text/plain\"],[\"set-cookie\",\"a=1\"],[\"set-cookie\",\"b=2\"],[\"x-b\",\"1, 2\"]],"
            + "\"keys\":[\"accept\",\"content-type\",\"set-cookie\",\"set-cookie\",\"x-b\"],\"values\":[\"*/*\",\"text/plain\",\"a=1\",\"b=2\",\"1, 2\"],"
            + "\"copy\":[[\"content-type\",\"text/plain\"],[\"set-cookie\",\"a=1\"],[\"set-cookie\",\"b=2\"],[\"x-b\",\"3\"]],\"original\":\"1, 2\","
            + "\"pairs\":[[\"a\",\"1, 2\"]],\"live\":[\"a\",\"b\",\"c\"],\"tag\":[\"[object Headers]\",\"[object Headers Iterator]\"],\"empty\":0,"
            + "\"name\":\"TypeError\",\"value\":\"TypeError\",\"nul\":\"TypeError\",\"wide\":\"TypeError\",\"pair\":\"TypeError\",\"none\":\"TypeError\","
            + "\"text\":\"TypeError\"}",
            bean.call("headers", STRING));
    }

    @Test
    void whatTheFetchStandardIsMadeOfIsAsOnNode() throws Exception {
        modules.module("/app/fetch-steps.js", resource("fetch-steps.js"));
        JsBean steps = new JsBean(group, "/app/fetch-steps.js", "Steps");

        assertEquals(resource("fetch-steps.json").strip(), steps.callAsync("run", STRING).get(20, TimeUnit.SECONDS));
        // there is no HTTP client, and so no fetch
        assertEquals("undefined", bean.call("fetchType", STRING));
    }

    private static String resource(String name) throws Exception {
        try (var stream = JsWebApisTest.class.getResourceAsStream(name)) {
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    @Test
    void randomValuesAndIdentifiersAreMadeAsABrowserMakesThem() {
        assertEquals("{\"same\":true,\"spread\":true,\"around\":true,\"big\":\"bigint\",\"uuid\":100,"
            + "\"floats\":\"TypeMismatchError true\",\"plain\":\"TypeMismatchError true\",\"large\":\"QuotaExceededError true\",\"subtle\":\"object\"}",
            bean.call("randoms", STRING));
    }

    @Test
    void theClockOfPerformanceRunsWithFractions() throws Exception {
        String clock = bean.callAsync("clock", STRING).get(10, TimeUnit.SECONDS);
        assertTrue(clock.contains("\"passed\":true"), clock);
        assertTrue(clock.contains("\"fractions\":true"), clock);
        assertTrue(clock.contains("\"origin\":true"), clock);
    }
}
