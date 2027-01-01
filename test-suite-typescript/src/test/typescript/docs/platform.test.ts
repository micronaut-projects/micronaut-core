import assert from "node:assert";
import { once } from "events";
import { format, inspect } from "node:util";
import { describe, expect, it } from "vitest";
import { inject } from "micronaut/test";
import { Uploads } from "./platform";

// An application source that uses the modules of Node.js the run time has, the process and the Web Crypto API
describe("what the run time has of Node.js and of the web", () => {
    it("serves a bean that uses node:events, node:path, a Buffer, process.env and crypto.subtle", async () => {
        const uploads = inject(Uploads);
        const stored: string[] = [];
        uploads.onStored((file, digest) => stored.push(`${file} ${digest.length}`));

        const result = await uploads.store("../../etc/report.txt", "abc");

        // the directory is the default, as the environment of the build names none
        expect(result).toBe("/var/uploads/report.txt YWJj ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        expect(stored).toEqual(["/var/uploads/report.txt 64"]);
    });

    it("has the environment of the JVM in process.env", () => {
        expect(process.env.UPLOADS_DIRECTORY).toBeUndefined();
        expect(process.env.PATH ?? process.env.Path).toBeTypeOf("string");
        // as Vitest sets it on Node.js where the environment names none
        expect(process.env.NODE_ENV).toBeTypeOf("string");
        expect(["linux", "darwin", "win32"]).toContain(process.platform);
    });

    it("imports the modules by their bare names, in a test as in the application", async () => {
        const { EventEmitter } = await import("node:events");
        const emitter = new EventEmitter();
        setTimeout(() => emitter.emit("ready", 1, "two"), 1);
        expect(await once(emitter, "ready")).toEqual([1, "two"]);
        assert.deepStrictEqual({ a: [1, 2] }, { a: [1, 2] });
        expect(() => assert.strictEqual(1, 2)).toThrow(assert.AssertionError);
        expect(format("%s has %d", "it", 2)).toBe("it has 2");
        expect(inspect({ a: new Map([["k", [1]]]) })).toBe("{ a: Map(1) { 'k' => [ 1 ] } }");
    });

    it("signs and verifies with a key of the Web Crypto API", async () => {
        const key = await crypto.subtle.generateKey({ name: "HMAC", hash: "SHA-256" }, false, ["sign", "verify"]);
        const data = new TextEncoder().encode("a message");
        const signature = await crypto.subtle.sign("HMAC", key, data);
        expect(signature.byteLength).toBe(32);
        expect(await crypto.subtle.verify("HMAC", key, signature, data)).toBe(true);
        expect(await crypto.subtle.verify("HMAC", key, signature, new TextEncoder().encode("another"))).toBe(false);
    });

    it("is told what to use for a module of Node.js that is not there", async () => {
        const name = "node:fs";
        await expect(import(name)).rejects.toThrow(/The module node:fs of Node.js is not supported.*ResourceLoader/);
    });
});
