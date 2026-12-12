import { EventEmitter, once, errorMonitor } from "node:events";
import BareEmitter, { on } from "events";
import { Buffer, transcode } from "node:buffer";
import bufferModule from "buffer";
import path, { win32 } from "node:path";
import { posix } from "path";
import util, { inspect, format, promisify, callbackify, inherits, types, isDeepStrictEqual, parseArgs } from "node:util";
import assert, { AssertionError, CallTracker } from "node:assert";
import strict from "node:assert/strict";
import * as bareAssert from "assert";

const thrown = (block) => {
    try {
        block();
        return "nothing";
    } catch (e) {
        return e.name + ": " + e.message;
    }
};

export class NodeModules {
    events() {
        const seen = [];
        const emitter = new EventEmitter();
        const first = (...args) => seen.push("first " + args.join(","));
        emitter.on("tick", first);
        emitter.once("tick", (value) => seen.push("once " + value));
        emitter.prependListener("tick", () => seen.push("prepended"));
        emitter.on("newListener", (name) => seen.push("new " + String(name)));
        seen.push(emitter.emit("tick", 1, 2));
        seen.push(emitter.emit("tick", 3));
        seen.push(emitter.emit("nothing"));
        emitter.off("tick", first);
        seen.push(emitter.listenerCount("tick") + " " + emitter.eventNames().join(","));
        // a listener that removes itself does not keep the next one from being called
        const self = () => {
            emitter.off("twice", self);
            seen.push("self");
        };
        emitter.on("twice", self);
        emitter.on("twice", () => seen.push("other"));
        emitter.emit("twice");
        emitter.emit("twice");
        // an error that nothing listens for is thrown
        seen.push(thrown(() => emitter.emit("error", new RangeError("too far"))));
        emitter.on(errorMonitor, (error) => seen.push("monitored " + error.message));
        emitter.on("error", (error) => seen.push("heard " + error.message));
        emitter.emit("error", new Error("again"));
        // a constructor written before classes calls the emitter as a function
        function Old() {
            EventEmitter.call(this);
        }
        inherits(Old, EventEmitter);
        const old = new Old();
        old.on("x", function () {
            seen.push("old " + (this === old) + " " + (old instanceof EventEmitter));
        });
        old.emit("x");
        class Mine extends BareEmitter {
        }
        seen.push(BareEmitter === EventEmitter && new Mine() instanceof EventEmitter && EventEmitter.EventEmitter === EventEmitter);
        seen.push(emitter.getMaxListeners() + " " + emitter.setMaxListeners(2).getMaxListeners());
        seen.push(thrown(() => on(emitter, "tick")));
        seen.push(thrown(() => new EventEmitter({ captureRejections: true })));
        return JSON.stringify(seen);
    }

    async onceResolves() {
        const emitter = new EventEmitter();
        setTimeout(() => emitter.emit("ready", 1, "two"), 1);
        const args = await once(emitter, "ready");
        const failing = once(emitter, "never");
        emitter.emit("error", new Error("broken"));
        const failed = await failing.catch((e) => e.message);
        const controller = new AbortController();
        const stopped = once(emitter, "never", { signal: controller.signal });
        controller.abort();
        const aborted = await stopped.catch((e) => e.name + " " + e.code);
        const target = new EventTarget();
        setTimeout(() => target.dispatchEvent(new Event("web")), 1);
        const [event] = await once(target, "web");
        return JSON.stringify({ args, failed, aborted, web: event.type, left: emitter.listenerCount("never") + emitter.listenerCount("error") });
    }

    buffers() {
        const text = Buffer.from("grüße €");
        const out = {
            utf8: [text.length, text.toString(), text.toString("utf8", 0, 2), Buffer.byteLength("€")],
            hex: [Buffer.from("héllo").toString("hex"), Buffer.from("68c3a96c6c6f", "hex").toString(), Buffer.from("abzz", "hex").length],
            base64: [Buffer.from("any carnal pleas").toString("base64"), Buffer.from("YW55IGNhcm5hbCBwbGVhcw==", "base64").toString(),
                Buffer.from([251, 255]).toString("base64url"), Buffer.from("-_8", "base64").toJSON().data, Buffer.from("YQ", "base64").toString()],
            latin1: [Buffer.from("é", "latin1").toJSON().data, Buffer.from([233, 65]).toString("latin1"), Buffer.from([233, 65]).toString("ascii")],
            utf16: [Buffer.from("hé", "utf16le").toJSON().data, Buffer.from([104, 0, 233, 0]).toString("ucs2")],
            is: [Buffer.isBuffer(text), Buffer.isBuffer(new Uint8Array(1)), text instanceof Uint8Array, Buffer.isEncoding("UTF-8"), Buffer.isEncoding("nope")],
            concat: Buffer.concat([Buffer.from("ab"), Buffer.from("cd"), new Uint8Array([101])]).toString(),
            alloc: [Buffer.alloc(3).toJSON().data, Buffer.alloc(5, "ab").toString(), Buffer.alloc(2, 7).toJSON().data],
            compare: [Buffer.compare(Buffer.from("a"), Buffer.from("b")), Buffer.from("abc").equals(Buffer.from("abc")), Buffer.from("b").compare(Buffer.from("a"))],
            search: [Buffer.from("this is a buffer").indexOf("is"), Buffer.from("this is a buffer").lastIndexOf("is"), Buffer.from("abc").includes("z"),
                Buffer.from("abc").indexOf(99), Buffer.from("abcabc").indexOf(Buffer.from("ca"))],
            json: JSON.stringify(Buffer.from("hi")),
            revived: Buffer.from(JSON.parse(JSON.stringify(Buffer.from("hi")))).toString(),
            inspected: inspect(Buffer.from("hello")),
            unknown: thrown(() => Buffer.from("a", "klingon")),
            missing: thrown(() => transcode(text, "utf8", "latin1")),
            module: bufferModule.Buffer === Buffer
        };
        // a slice is a view of the same bytes
        const whole = Buffer.from("abcdef");
        const part = whole.slice(1, 3);
        part[0] = 0x58;
        out.slice = [whole.toString(), part.toString(), Buffer.isBuffer(part), Buffer.isBuffer(whole.subarray(2))];
        const copied = Buffer.alloc(4, "-");
        out.copy = [whole.copy(copied, 1, 0, 2), copied.toString()];
        const written = Buffer.alloc(6);
        out.write = [written.write("héllo wörld"), written.toString(), written.write("ab", 4), written.write("€€", 0, 4), written.toString("hex")];
        const numbers = Buffer.alloc(16);
        numbers.writeUInt8(255, 0);
        numbers.writeInt16LE(-2, 1);
        numbers.writeUInt32BE(0xdeadbeef, 3);
        numbers.writeDoubleLE(1.5, 7);
        out.numbers = [numbers.readUInt8(0), numbers.readInt16LE(1), numbers.readUint32BE(3).toString(16), numbers.readDoubleLE(7), numbers.readUInt16BE(3),
            numbers.readInt8(0), numbers.readUIntBE(3, 3).toString(16), thrown(() => numbers.readUInt32LE(14)), thrown(() => numbers.writeUInt8(256, 0))];
        const big = Buffer.alloc(8);
        big.writeBigInt64BE(-5n);
        out.big = [String(big.readBigInt64BE()), String(big.readBigUInt64BE())];
        out.swapped = Buffer.from([1, 2, 3, 4]).swap16().toJSON().data;
        return JSON.stringify(out);
    }

    paths() {
        return JSON.stringify({
            join: [path.join("/a", "b", "../c", "./d.txt"), path.join("a", "", "b/"), path.join(), path.join("..", "x")],
            normalize: [path.normalize("/a//b/../c/."), path.normalize("a/../.."), path.normalize("./"), path.normalize("")],
            resolve: [path.resolve("/a/b", "../c"), path.resolve("/a", "/b", "c"), path.resolve("x").endsWith("/x") && path.isAbsolute(path.resolve("x"))],
            relative: [path.relative("/data/a/b", "/data/c"), path.relative("/a", "/a"), path.relative("/a", "/a/b/c")],
            dirname: [path.dirname("/a/b/c.txt"), path.dirname("/a"), path.dirname("a"), path.dirname("/a/b/"), path.dirname("/")],
            basename: [path.basename("/a/b/c.txt"), path.basename("/a/b/c.txt", ".txt"), path.basename("/a/b/"), path.basename("")],
            extname: [path.extname("index.html"), path.extname("index.coffee.md"), path.extname("index."), path.extname("index"), path.extname(".index")],
            parse: path.parse("/home/user/file.txt"),
            format: [path.format({ dir: "/home/user", base: "file.txt" }), path.format({ root: "/", name: "file", ext: "txt" })],
            constants: [path.sep, path.delimiter, path.isAbsolute("/a"), path.isAbsolute("a"), posix === path, path.posix === path],
            windows: thrown(() => win32.join("a", "b")),
            type: thrown(() => path.join("a", 1))
        });
    }

    utilities() {
        class Point {
            constructor(x, y) {
                this.x = x;
                this.y = y;
            }
        }
        const cycle = { name: "loop" };
        cycle.self = cycle;
        const nested = { a: { b: { c: { d: 1 } } } };
        function Animal() {
        }
        function Dog() {
        }
        inherits(Dog, Animal);
        return JSON.stringify({
            format: [format("%s is %d years and %i, %f%%", "Ann", 42.5, "7.9", "1.5"), format("%j %o", { a: [1] }, "x"), format("a", "b", 3, { c: null }),
                format("%s", { a: 1 }), format("%s %s", "only"), format(1, "2"), format("%c styled", "color: red"), format("%s", 12n), format("100%")],
            primitives: [inspect("it's"), inspect(-0), inspect(10n), inspect(undefined), inspect(null), inspect(Symbol("s")), inspect(true)],
            objects: [inspect({ a: 1, "b-c": "x", [Symbol("k")]: 2 }), inspect([1, "two", [3]]), inspect(new Point(1, 2)), inspect(Object.create(null)), inspect({})],
            collections: [inspect(new Map([["a", 1]])), inspect(new Set([1, "x"])), inspect(new Uint8Array([1, 2])), inspect([1, , 3]), inspect(new Array(3))],
            others: [inspect(/a+/gi), inspect(new Date(0)), inspect(function named() {}), inspect(() => 1), inspect(class A extends Point {}), inspect(Symbol.iterator),
                inspect(new Number(3)), inspect(new String("s"))],
            depth: [inspect(nested), inspect(nested, { depth: 0 }), inspect(nested, { depth: null })],
            cycle: inspect(cycle),
            long: inspect({ first: "a".repeat(30), second: "b".repeat(30), third: ["c".repeat(20)] }),
            many: inspect(Array.from({ length: 120 }, (ignored, i) => i)).endsWith("99,\n  ... 20 more items\n]"),
            error: inspect(new RangeError("too far")).startsWith("RangeError: too far\n    at "),
            custom: inspect({ [inspect.custom]: (depth, options) => "custom " + depth + " " + options.breakLength }),
            types: [types.isPromise(Promise.resolve()), types.isDate(new Date()), types.isRegExp(/a/), types.isMap(new Map()), types.isSet(new Map()),
                types.isTypedArray(new Uint8Array(1)), types.isUint8Array(new Uint16Array(1)), types.isNativeError(new TypeError()), types.isAsyncFunction(async () => 1),
                types.isGeneratorFunction(function* () {}), types.isBoxedPrimitive(new Number(1)), types.isArrayBuffer(new ArrayBuffer(1)), types.isDate({})],
            inherits: [new Dog() instanceof Animal, Dog.super_ === Animal],
            deep: [isDeepStrictEqual({ a: [1, { b: new Map([[1, new Set([2])]]) }] }, { a: [1, { b: new Map([[1, new Set([2])]]) }] }), isDeepStrictEqual([1], ["1"]),
                isDeepStrictEqual(new Date(1), new Date(1)), isDeepStrictEqual({ a: 1 }, { a: 1, b: undefined }), isDeepStrictEqual(NaN, NaN), isDeepStrictEqual(0, -0),
                isDeepStrictEqual(new Point(1, 2), { x: 1, y: 2 })],
            legacy: [util.isArray([]), util.isString("s"), util.format === format, util.stripVTControlCharacters("\u001b[31mred\u001b[0m")],
            missing: [thrown(() => parseArgs({})), thrown(() => types.isProxy({}))]
        });
    }

    async promises() {
        const read = (name, callback) => setTimeout(() => name === "bad" ? callback(new Error("no " + name)) : callback(null, name.toUpperCase()), 1);
        const reading = promisify(read);
        const custom = () => undefined;
        custom[promisify.custom] = () => Promise.resolve("custom");
        const back = callbackify(async (value) => {
            if (value < 0) {
                throw new Error("negative");
            }
            return value * 2;
        });
        const called = (value) => new Promise((resolve) => back(value, (error, result) => resolve(error ? error.message : result)));
        return JSON.stringify({
            resolved: await reading("good"),
            rejected: await reading("bad").catch((e) => e.message),
            custom: await promisify(custom)(),
            callback: [await called(4), await called(-1)]
        });
    }

    assertions() {
        const failure = (block) => {
            try {
                block();
                return "passed";
            } catch (e) {
                return e instanceof AssertionError ? [e.name, e.code, e.operator, e.generatedMessage, e.message.split("\n")[0]] : "other " + e;
            }
        };
        return JSON.stringify({
            ok: [failure(() => assert(1)), failure(() => assert(0)), failure(() => assert.ok("", "empty")), failure(() => assert.ok(true))],
            equal: [failure(() => assert.equal(1, "1")), failure(() => assert.equal(1, 2)), failure(() => assert.notEqual(1, "1")), failure(() => assert.equal(NaN, NaN))],
            strictEqual: [failure(() => assert.strictEqual(1, 1)), failure(() => assert.strictEqual(1, "1")), failure(() => assert.notStrictEqual(1, 1)),
                failure(() => assert.strictEqual(NaN, NaN)), failure(() => assert.strictEqual(0, -0))],
            deep: [failure(() => assert.deepStrictEqual({ a: [1, 2] }, { a: [1, 2] })), failure(() => assert.deepStrictEqual({ a: 1 }, { a: "1" })),
                failure(() => assert.deepEqual({ a: 1 }, { a: "1" })), failure(() => assert.notDeepStrictEqual([1], [1])), failure(() => assert.deepStrictEqual([1], [1, 2]))],
            values: (() => {
                try {
                    assert.strictEqual("a", "b");
                } catch (e) {
                    return [e.actual, e.expected, e instanceof Error];
                }
                return null;
            })(),
            throws: [failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, TypeError)), failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, /wrong/)), failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, { name: "TypeError", message: "wrong" })), failure(() => assert.throws(() => 1)), failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, /right/)), failure(() => assert.throws(() => {
                throw new TypeError("wrong");
            }, RangeError)), failure(() => assert.doesNotThrow(() => {
                throw new Error("thrown");
            })), failure(() => assert.doesNotThrow(() => 1))],
            others: [failure(() => assert.fail("boom")), failure(() => assert.fail()), failure(() => assert.ifError(null)), failure(() => assert.ifError(new Error("e"))),
                failure(() => assert.match("abc", /b/)), failure(() => assert.match("abc", /z/)), failure(() => assert.doesNotMatch("abc", /b/))],
            strict: [failure(() => strict.equal(1, "1")), failure(() => strict.deepEqual([1], ["1"])), failure(() => assert.strict.equal(1, 1)), strict === assert.strict,
                bareAssert.default === assert, bareAssert.strictEqual === assert.strictEqual],
            custom: failure(() => assert.strictEqual(1, 2, new RangeError("mine"))),
            missing: thrown(() => new CallTracker())
        });
    }

    async rejections() {
        const outcome = async (promise) => {
            try {
                await promise;
                return "passed";
            } catch (e) {
                return e instanceof AssertionError ? e.operator + ": " + e.message.split("\n")[0] : "other " + e.message;
            }
        };
        return JSON.stringify([
            await outcome(assert.rejects(Promise.reject(new TypeError("no")), TypeError)),
            await outcome(assert.rejects(async () => {
                throw new Error("no");
            }, /no/)),
            await outcome(assert.rejects(Promise.resolve(1))),
            await outcome(assert.doesNotReject(Promise.resolve(1))),
            await outcome(assert.doesNotReject(Promise.reject(new Error("no"))))
        ]);
    }

    async unsupported() {
        const out = [];
        for (const name of ["node:fs", "fs", "node:fs/promises", "node:http", "net", "node:child_process", "node:crypto", "node:worker_threads", "node:nothing"]) {
            out.push(await import(name).then(() => name + " loaded", (e) => e.message));
        }
        // a path of the application that has the name of a module of Node.js is a path
        out.push(await import("./test").then(() => "loaded", (e) => e.message));
        return out.join("\n");
    }
}
