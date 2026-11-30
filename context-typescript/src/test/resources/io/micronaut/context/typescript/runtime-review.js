import { EventEmitter } from "node:events";
import assert, { AssertionError } from "node:assert";
import path from "node:path";
import { Buffer, isUtf8 } from "node:buffer";

// what a block throws, as its class and the first line of its message, or that it passed
const failure = (block) => {
    try {
        block();
        return "passed";
    } catch (e) {
        return (e instanceof AssertionError ? "AssertionError" : e?.name ?? typeof e) + ": " + String(e?.message).split("\n")[0];
    }
};
const hex = (bytes) => Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
const source = (...chunks) => new ReadableStream({
    start(controller) {
        chunks.forEach((chunk) => controller.enqueue(chunk));
        controller.close();
    }
});
const collect = async (stream) => {
    const chunks = [];
    for await (const chunk of stream) {
        chunks.push(chunk);
    }
    return chunks;
};
const tick = (milliseconds = 10) => new Promise((resolve) => setTimeout(resolve, milliseconds));

// What the review of the run time found, each method trying one part of it
export class RuntimeReview {
    async bytes() {
        const text = "é".repeat(40000) + "€😀";
        const encoded = new TextEncoder().encode(text);
        const random = crypto.getRandomValues(new Uint8Array(64));
        const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode("abc")));
        return JSON.stringify({
            length: encoded.length,
            own: encoded.buffer.byteLength === encoded.length && Object.prototype.toString.call(encoded.buffer),
            ends: hex(encoded.subarray(encoded.length - 7)),
            round: new TextDecoder().decode(encoded) === text,
            lone: hex(new TextEncoder().encode("a\uD800b")),
            random: random.length + " " + random.some((byte) => byte !== 0),
            uuid: /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/.test(crypto.randomUUID()),
            digest: hex(digest),
            blob: await new Blob(["é€"]).text()
        });
    }

    decoding() {
        const fatal = new TextDecoder("utf-8", { fatal: true });
        const streamed = new TextDecoder();
        const parts = [[0xf0, 0x9f], [0x98], [0x80, 0x61]].map((part) => streamed.decode(new Uint8Array(part), { stream: true }));
        parts.push(streamed.decode());
        const fatalStream = new TextDecoder("utf-8", { fatal: true });
        const fatalParts = [fatalStream.decode(new Uint8Array([0xc3]), { stream: true }), fatalStream.decode(new Uint8Array([0xa9]))];
        return JSON.stringify({
            invalid: failure(() => fatal.decode(new Uint8Array([0x61, 0xff]))),
            overlong: failure(() => fatal.decode(new Uint8Array([0xc0, 0xaf]))),
            surrogate: failure(() => fatal.decode(new Uint8Array([0xed, 0xa0, 0x80]))),
            truncated: failure(() => fatal.decode(new Uint8Array([0x61, 0xe2, 0x82]))),
            valid: fatal.decode(new Uint8Array([0xef, 0xbb, 0xbf, 0x61, 0xc3, 0xa9])),
            again: fatal.decode(new Uint8Array([0x62])),
            replaced: new TextDecoder().decode(new Uint8Array([0x61, 0xff, 0x62])).split("").map((character) => character.charCodeAt(0)),
            parts,
            fatalParts,
            view: new TextDecoder().decode(new Uint8Array([0x78, 0x61, 0x62, 0x79]).subarray(1, 3))
        });
    }

    headers() {
        const headers = new Headers([["b", "2"], ["a", "1"], ["set-cookie", "x"], ["set-cookie", "y"]]);
        const seen = [];
        for (const [name, value] of headers) {
            seen.push(name + "=" + value);
            if (name === "a") {
                headers.append("c", "3");
                headers.delete("b");
            }
        }
        const keys = [...headers.keys()];
        headers.set("a", "9");
        // a pair that is changed changes nothing of the headers
        headers.entries().next().value[1] = "changed";
        return JSON.stringify({ seen, keys, after: [...headers.entries()].map((pair) => pair.join("=")) });
    }

    urls() {
        const url = new URL("https://example.com/a b/é?q=ü&x=1#f g");
        const params = new URLSearchParams("a=%C3%A9&b=+c&d=%F0%9F%98%80&e=%zz&f=plain");
        return JSON.stringify({
            href: url.href,
            search: [...url.searchParams].map((pair) => pair.join("=")),
            params: [...params].map((pair) => pair.join("=")),
            encoded: new URLSearchParams({ k: "é €😀 &=", lone: "\uD800" }).toString(),
            plain: new URL("http://h/plain/path?x=y").pathname
        });
    }

    buffers() {
        const whole = Buffer.alloc(16);
        const part = whole.subarray(4, 12);
        part.writeUInt32BE(0x01020304, 0);
        part.writeInt16LE(-2, 4);
        return JSON.stringify({
            whole: whole.toString("hex"),
            read: [part.readUInt32BE(0), part.readInt16LE(4), part.readUInt8(1), whole.readUInt32BE(4)],
            range: failure(() => part.readUInt32LE(6)),
            text: [Buffer.from("héllo").toString("utf8"), Buffer.from([0xef, 0xbb, 0xbf, 0x61]).toString().length, Buffer.from("x").toString()],
            utf8: [isUtf8(Buffer.from([0xff])), isUtf8(Buffer.from("é"))]
        });
    }

    async pipes() {
        const controller = new AbortController();
        const signal = controller.signal;
        let listening = 0;
        const add = signal.addEventListener.bind(signal);
        const remove = signal.removeEventListener.bind(signal);
        signal.addEventListener = (type, listener, options) => {
            listening++;
            add(type, listener, options);
        };
        signal.removeEventListener = (type, listener, options) => {
            listening--;
            remove(type, listener, options);
        };
        const written = [];
        for (let i = 0; i < 3; i++) {
            await source("a" + i).pipeTo(new WritableStream({
                write(chunk) {
                    written.push(chunk);
                }
            }), { signal });
        }
        const through = await collect(source("t").pipeThrough(new TransformStream(), { signal }));
        await tick();
        return JSON.stringify({ written, through, listening });
    }

    async strategies() {
        const pulls = [];
        new ReadableStream({
            pull(controller) {
                pulls.push(controller.desiredSize);
                controller.enqueue(new Uint8Array(4));
                if (pulls.length >= 10) {
                    controller.close();
                }
            }
        }, new ByteLengthQueuingStrategy({ highWaterMark: 10 }));
        let sized;
        new ReadableStream({
            start(controller) {
                sized = controller;
                controller.enqueue("abc");
                controller.enqueue("de");
            }
        }, { highWaterMark: 10, size: (chunk) => chunk.length });
        let thrown;
        const failing = new ReadableStream({
            start(controller) {
                try {
                    controller.enqueue("x");
                } catch (e) {
                    thrown = e.message;
                }
            }
        }, {
            size: () => {
                throw new Error("measured");
            }
        });
        const failed = await failing.getReader().read().then(() => "read", (e) => "rejected " + e.message);
        let transformed = 0;
        const transform = new TransformStream({
            transform(chunk, controller) {
                transformed++;
                controller.enqueue(chunk);
            }
        }, undefined, new ByteLengthQueuingStrategy({ highWaterMark: 8 }));
        const writer = transform.writable.getWriter();
        for (let i = 0; i < 5; i++) {
            writer.write(new Uint8Array(3)).catch(() => undefined);
        }
        await tick(20);
        // a queue that is read empty and filled again measures what it holds then
        let refilled;
        const refillReader = new ReadableStream({
            start(controller) {
                refilled = controller;
                controller.enqueue("abc");
            }
        }, { highWaterMark: 10, size: (chunk) => chunk.length }).getReader();
        await refillReader.read();
        refilled.enqueue("de");
        refilled.enqueue("f");
        await refillReader.read();
        return JSON.stringify({
            pulls,
            desired: sized.desiredSize,
            thrown,
            failed,
            negative: failure(() => new ReadableStream({}, { highWaterMark: -1 })),
            transformed,
            refilled: refilled.desiredSize
        });
    }

    aborted() {
        const target = new EventTarget();
        const seen = [];
        target.addEventListener("ping", () => seen.push("aborted signal"), { signal: AbortSignal.abort() });
        const controller = new AbortController();
        target.addEventListener("ping", () => seen.push("live signal"), { signal: controller.signal });
        target.dispatchEvent(new Event("ping"));
        controller.abort();
        target.dispatchEvent(new Event("ping"));
        return JSON.stringify(seen);
    }

    hosts() {
        const set = (href, member, value) => {
            const url = new URL(href);
            url[member] = value;
            return url.href;
        };
        return JSON.stringify([
            set("http://example.net/path", "hostname", "[::1]"),
            set("http://example.net:8080/path", "hostname", "[::1]"),
            set("http://example.net/path", "hostname", "example.com:8080"),
            set("http://example.net/path", "hostname", "example.com/stuff"),
            set("http://example.net/path", "hostname", "a\\b"),
            set("http://example.net/path", "host", "[::1]:8080"),
            set("http://example.net/path", "host", "user@evil.com"),
            set("http://example.net/path", "host", "example.com/evil"),
            set("http://example.net:8080/path", "host", "example.com"),
            set("http://example.net/path", "host", "example.com:65536"),
            set("http://example.net/path", "host", "example.com:80"),
            set("http://example.net/path", "host", "example.com:81x"),
            set("http://example.net/path", "host", ""),
            set("foo://example.net/path", "host", ""),
            set("file:///tmp/x", "host", "localhost"),
            set("mailto:me@example.net", "host", "example.com")
        ]);
    }

    emitters() {
        const seen = [];
        const listener = (value) => seen.push(value);
        const emitter = new EventEmitter();
        emitter.once("e", listener);
        emitter.on("e", listener);
        emitter.emit("e", 1);
        emitter.emit("e", 2);
        const counts = [emitter.listenerCount("e")];
        const other = new EventEmitter();
        other.once("e", listener);
        other.on("e", listener);
        other.rawListeners("e")[0](3);
        counts.push(other.listenerCount("e"));
        other.emit("e", 4);
        return JSON.stringify({ seen, counts });
    }

    assertions() {
        class Plain {
        }
        class Other {
        }
        const NumberFormat = Java.type("java.lang.NumberFormatException");
        const IllegalState = Java.type("java.lang.IllegalStateException");
        const parse = () => Java.type("java.lang.Integer").parseInt("x");
        return JSON.stringify([
            failure(() => assert.throws(() => {
                throw new Plain();
            }, Plain)),
            failure(() => assert.throws(() => {
                throw new Other();
            }, Plain)),
            failure(() => assert.throws(parse, NumberFormat)),
            failure(() => assert.throws(parse, IllegalState)),
            failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, RangeError)),
            failure(() => assert.throws(() => {
                throw new Error("x");
            }, (e) => e.message === "x")),
            failure(() => assert.throws(() => 1, IllegalState)),
            failure(() => assert.doesNotThrow(parse, NumberFormat))
        ]);
    }

    async rejections() {
        class Plain {
        }
        const outcome = (promise) => promise.then(() => "passed", (e) => (e instanceof AssertionError ? "AssertionError" : e?.name) + ": " + String(e?.message).split("\n")[0]);
        return JSON.stringify([
            await outcome(assert.rejects(Promise.reject(new Plain()), Plain)),
            await outcome(assert.rejects(Promise.reject(new Error("no")), Plain))
        ]);
    }

    paths() {
        const cwd = process.cwd;
        try {
            process.cwd = () => "C:\\Users\\me";
            return JSON.stringify([failure(() => path.resolve("a")), path.resolve("/x", "y")]);
        } finally {
            process.cwd = cwd;
        }
    }

    badHeaders() {
        return fetch("http://localhost/bad").then(() => "resolved", (e) => e.name + ": " + e.message + " (" + e.cause?.message + ")");
    }

    async body() {
        const response = await fetch("http://localhost/body");
        const bytes = new Uint8Array(await response.arrayBuffer());
        const form = await fetch("http://localhost/body").then((again) => again.formData()).then(() => "read", (e) => e.name + ": " + e.message);
        return JSON.stringify({ length: bytes.length, sum: bytes.reduce((sum, byte) => sum + byte, 0), last: bytes[bytes.length - 1], form });
    }

    trace(logger) {
        const caller = () => globalThis.__micronautConsole(logger).trace("here");
        caller();
        return "traced";
    }
}
