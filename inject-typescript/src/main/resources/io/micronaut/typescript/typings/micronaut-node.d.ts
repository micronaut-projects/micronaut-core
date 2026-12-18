// What the run time has of Node.js: a process with the environment of the JVM, and six modules that need nothing
// but the language and the run time, each a subset of the module of Node.js. Hand-written, and written only where the project has no
// @types/node: those declare all of Node.js, which is not there.

/** What tells where the code runs. It is no process of Node.js: there is no argv, no exit and no nextTick. */
interface MicronautProcess {
    /** The variables of the environment of the JVM. What is assigned is seen in the event loop that assigned it. */
    env: Record<string, string | undefined>;
    /** The operating system as Node.js names it: "linux", "darwin", "win32". */
    readonly platform: string;
    /** The architecture of the processor as Node.js names it: "x64", "arm64". */
    readonly arch: string;
    /** The identifier of the process of the JVM. */
    readonly pid: number;
    /** The working directory of the JVM. */
    cwd(): string;
    /** The version of GraalVM. There is no version of Node.js. */
    readonly versions: { readonly graalvm?: string; readonly node?: undefined };
}

declare var process: MicronautProcess;

declare module "node:async_hooks" {
    /**
     * A store that a call is run with, and that every function of the call finds. The store is kept in the propagated
     * context of Micronaut: it is there after each await of a function the build compiled, and after a blocking call
     * of Java. A storage and its stores are those of one event loop.
     */
    export class AsyncLocalStorage<T> {
        constructor(options?: { name?: string; defaultValue?: T });
        /** The name the storage was given, or an empty text. */
        readonly name: string;
        /** Runs the function with the store, and answers what it returns. */
        run<R, A extends any[]>(store: T, callback: (...args: A) => R, ...args: A): R;
        /** Runs the function with no store. */
        exit<R, A extends any[]>(callback: (...args: A) => R, ...args: A): R;
        /** The store of the call, or the default value where the call has none. */
        getStore(): T | undefined;
        /** A function that calls the given one with the context of the call that bound it. */
        static bind<F extends (...args: any[]) => any>(fn: F): F;
        /** A function that runs what it is handed with the context of the call that took the snapshot. */
        static snapshot(): <R, A extends any[]>(fn: (...args: A) => R, ...args: A) => R;
    }

    /** What a library creates to call a callback later with the context it was created in. */
    export class AsyncResource {
        constructor(type: string);
        readonly type: string;
        runInAsyncScope<This, R, A extends any[]>(fn: (this: This, ...args: A) => R, thisArg?: This, ...args: A): R;
        bind<F extends (...args: any[]) => any>(fn: F, thisArg?: unknown): F;
        static bind<F extends (...args: any[]) => any>(fn: F, type?: string, thisArg?: unknown): F;
        emitDestroy(): this;
        /** Always 0: there are no identifiers of asynchronous resources. */
        asyncId(): number;
        /** Always 0. */
        triggerAsyncId(): number;
    }

    /** Always 0: there are no identifiers of asynchronous resources. */
    export function executionAsyncId(): number;
    /** Always 0. */
    export function triggerAsyncId(): number;

    const asyncHooks: {
        AsyncLocalStorage: typeof AsyncLocalStorage;
        AsyncResource: typeof AsyncResource;
        executionAsyncId: typeof executionAsyncId;
        triggerAsyncId: typeof triggerAsyncId;
    };
    export default asyncHooks;
}

declare module "async_hooks" {
    export * from "node:async_hooks";
    export { default } from "node:async_hooks";
}

declare module "node:events" {
    type EventName = string | symbol;
    type Listener = (...args: any[]) => void;

    export class EventEmitter {
        constructor(options?: { captureRejections?: false });
        static defaultMaxListeners: number;
        static readonly errorMonitor: typeof errorMonitor;
        static once(emitter: EventEmitter | EventTarget, eventName: EventName, options?: { signal?: AbortSignal }): Promise<any[]>;
        static listenerCount(emitter: EventEmitter, eventName: EventName): number;
        static getEventListeners(emitter: EventEmitter, eventName: EventName): Function[];
        static getMaxListeners(emitter: EventEmitter): number;
        static setMaxListeners(count: number, ...emitters: EventEmitter[]): void;
        addListener(eventName: EventName, listener: Listener): this;
        on(eventName: EventName, listener: Listener): this;
        once(eventName: EventName, listener: Listener): this;
        prependListener(eventName: EventName, listener: Listener): this;
        prependOnceListener(eventName: EventName, listener: Listener): this;
        removeListener(eventName: EventName, listener: Listener): this;
        off(eventName: EventName, listener: Listener): this;
        removeAllListeners(eventName?: EventName): this;
        emit(eventName: EventName, ...args: any[]): boolean;
        listenerCount(eventName: EventName, listener?: Function): number;
        listeners(eventName: EventName): Function[];
        rawListeners(eventName: EventName): Function[];
        eventNames(): EventName[];
        setMaxListeners(count: number): this;
        getMaxListeners(): number;
    }

    export const errorMonitor: unique symbol;
    export let defaultMaxListeners: number;
    export function once(emitter: EventEmitter | EventTarget, eventName: EventName, options?: { signal?: AbortSignal }): Promise<any[]>;
    export function listenerCount(emitter: EventEmitter, eventName: EventName): number;
    export function getEventListeners(emitter: EventEmitter, eventName: EventName): Function[];
    export function getMaxListeners(emitter: EventEmitter): number;
    export function setMaxListeners(count: number, ...emitters: EventEmitter[]): void;
    export default EventEmitter;
}

declare module "events" {
    export * from "node:events";
    export { default } from "node:events";
}

declare module "node:buffer" {
    export type BufferEncoding = "utf8" | "utf-8" | "hex" | "base64" | "base64url" | "latin1" | "binary" | "ascii" | "utf16le" | "utf-16le" | "ucs2" | "ucs-2";

    /** What makes a Buffer: there is no constructor, as Node.js has deprecated its own. */
    export interface BufferConstructor {
        readonly prototype: Buffer;
        from(text: string, encoding?: BufferEncoding): Buffer<ArrayBuffer>;
        /** A view of the buffer, and no copy. */
        from<TArrayBuffer extends ArrayBufferLike>(buffer: TArrayBuffer, byteOffset?: number, length?: number): Buffer<TArrayBuffer>;
        from(values: ArrayLike<number> | Iterable<number> | ArrayBufferView | { type: "Buffer"; data: number[] }): Buffer<ArrayBuffer>;
        of(...values: number[]): Buffer<ArrayBuffer>;
        alloc(size: number, fill?: string | number | Uint8Array, encoding?: BufferEncoding): Buffer<ArrayBuffer>;
        allocUnsafe(size: number): Buffer<ArrayBuffer>;
        allocUnsafeSlow(size: number): Buffer<ArrayBuffer>;
        isBuffer(value: unknown): value is Buffer;
        isEncoding(encoding: string): encoding is BufferEncoding;
        byteLength(value: string | ArrayBufferView | ArrayBuffer, encoding?: BufferEncoding): number;
        concat(list: readonly Uint8Array[], totalLength?: number): Buffer<ArrayBuffer>;
        compare(a: Uint8Array, b: Uint8Array): -1 | 0 | 1;
        poolSize: number;
    }

    /** A Uint8Array with the methods of Node.js that read and write text and numbers. */
    export interface Buffer<TArrayBuffer extends ArrayBufferLike = ArrayBufferLike> extends Uint8Array<TArrayBuffer> {
        toString(encoding?: BufferEncoding, start?: number, end?: number): string;
        toJSON(): { type: "Buffer"; data: number[] };
        equals(other: Uint8Array): boolean;
        compare(target: Uint8Array, targetStart?: number, targetEnd?: number, sourceStart?: number, sourceEnd?: number): -1 | 0 | 1;
        copy(target: Uint8Array, targetStart?: number, sourceStart?: number, sourceEnd?: number): number;
        /** A view of the same bytes, as subarray gives one, and no copy. It is declared as the slice of a Uint8Array is, which copies. */
        slice(start?: number, end?: number): Buffer<ArrayBuffer>;
        subarray(start?: number, end?: number): Buffer<TArrayBuffer>;
        write(text: string, encoding?: BufferEncoding): number;
        write(text: string, offset: number, encoding?: BufferEncoding): number;
        write(text: string, offset: number, length: number, encoding?: BufferEncoding): number;
        fill(value: string | number | Uint8Array, offset?: number, end?: number, encoding?: BufferEncoding): this;
        indexOf(value: string | number | Uint8Array, byteOffset?: number, encoding?: BufferEncoding): number;
        lastIndexOf(value: string | number | Uint8Array, byteOffset?: number, encoding?: BufferEncoding): number;
        includes(value: string | number | Uint8Array, byteOffset?: number, encoding?: BufferEncoding): boolean;
        swap16(): this;
        swap32(): this;
        swap64(): this;
        readUInt8(offset?: number): number;
        readUint8(offset?: number): number;
        readInt8(offset?: number): number;
        readUInt16LE(offset?: number): number;
        readUint16LE(offset?: number): number;
        readUInt16BE(offset?: number): number;
        readUint16BE(offset?: number): number;
        readInt16LE(offset?: number): number;
        readInt16BE(offset?: number): number;
        readUInt32LE(offset?: number): number;
        readUint32LE(offset?: number): number;
        readUInt32BE(offset?: number): number;
        readUint32BE(offset?: number): number;
        readInt32LE(offset?: number): number;
        readInt32BE(offset?: number): number;
        readBigUInt64LE(offset?: number): bigint;
        readBigUint64LE(offset?: number): bigint;
        readBigUInt64BE(offset?: number): bigint;
        readBigUint64BE(offset?: number): bigint;
        readBigInt64LE(offset?: number): bigint;
        readBigInt64BE(offset?: number): bigint;
        readFloatLE(offset?: number): number;
        readFloatBE(offset?: number): number;
        readDoubleLE(offset?: number): number;
        readDoubleBE(offset?: number): number;
        readUIntLE(offset: number, byteLength: number): number;
        readUintLE(offset: number, byteLength: number): number;
        readUIntBE(offset: number, byteLength: number): number;
        readUintBE(offset: number, byteLength: number): number;
        readIntLE(offset: number, byteLength: number): number;
        readIntBE(offset: number, byteLength: number): number;
        writeUInt8(value: number, offset?: number): number;
        writeUint8(value: number, offset?: number): number;
        writeInt8(value: number, offset?: number): number;
        writeUInt16LE(value: number, offset?: number): number;
        writeUint16LE(value: number, offset?: number): number;
        writeUInt16BE(value: number, offset?: number): number;
        writeUint16BE(value: number, offset?: number): number;
        writeInt16LE(value: number, offset?: number): number;
        writeInt16BE(value: number, offset?: number): number;
        writeUInt32LE(value: number, offset?: number): number;
        writeUint32LE(value: number, offset?: number): number;
        writeUInt32BE(value: number, offset?: number): number;
        writeUint32BE(value: number, offset?: number): number;
        writeInt32LE(value: number, offset?: number): number;
        writeInt32BE(value: number, offset?: number): number;
        writeBigUInt64LE(value: bigint, offset?: number): number;
        writeBigUint64LE(value: bigint, offset?: number): number;
        writeBigUInt64BE(value: bigint, offset?: number): number;
        writeBigUint64BE(value: bigint, offset?: number): number;
        writeBigInt64LE(value: bigint, offset?: number): number;
        writeBigInt64BE(value: bigint, offset?: number): number;
        writeFloatLE(value: number, offset?: number): number;
        writeFloatBE(value: number, offset?: number): number;
        writeDoubleLE(value: number, offset?: number): number;
        writeDoubleBE(value: number, offset?: number): number;
        writeUIntLE(value: number, offset: number, byteLength: number): number;
        writeUintLE(value: number, offset: number, byteLength: number): number;
        writeUIntBE(value: number, offset: number, byteLength: number): number;
        writeUintBE(value: number, offset: number, byteLength: number): number;
        writeIntLE(value: number, offset: number, byteLength: number): number;
        writeIntBE(value: number, offset: number, byteLength: number): number;
    }

    export const Buffer: BufferConstructor;

    export const kMaxLength: number;
    export const kStringMaxLength: number;
    export const constants: { readonly MAX_LENGTH: number; readonly MAX_STRING_LENGTH: number };
    export function isUtf8(bytes: ArrayBuffer | ArrayBufferView): boolean;
    export function isAscii(bytes: ArrayBuffer | ArrayBufferView): boolean;
    /** How many bytes the inspection of a buffer shows. */
    export let INSPECT_MAX_BYTES: number;
    export const atob: typeof globalThis.atob;
    export const btoa: typeof globalThis.btoa;
    export const Blob: typeof globalThis.Blob;
    export const File: typeof globalThis.File;
    const module: {
        Buffer: typeof Buffer; kMaxLength: number; kStringMaxLength: number; constants: typeof constants; isUtf8: typeof isUtf8; isAscii: typeof isAscii;
        INSPECT_MAX_BYTES: number; atob: typeof atob; btoa: typeof btoa; Blob: typeof Blob; File: typeof File;
    };
    export default module;
}

declare module "buffer" {
    export * from "node:buffer";
    export { default } from "node:buffer";
}

declare module "node:path" {
    export interface ParsedPath {
        root: string;
        dir: string;
        base: string;
        ext: string;
        name: string;
    }

    /** The paths of POSIX, with a forward slash, on every system. */
    export interface PosixPath {
        readonly sep: "/";
        readonly delimiter: ":";
        readonly posix: PosixPath;
        isAbsolute(path: string): boolean;
        normalize(path: string): string;
        join(...paths: string[]): string;
        /** Resolves against the working directory of the JVM where no path is absolute. */
        resolve(...paths: string[]): string;
        relative(from: string, to: string): string;
        dirname(path: string): string;
        basename(path: string, suffix?: string): string;
        extname(path: string): string;
        parse(path: string): ParsedPath;
        format(path: Partial<ParsedPath>): string;
        toNamespacedPath(path: string): string;
    }

    export const sep: "/";
    export const delimiter: ":";
    export const posix: PosixPath;
    export function isAbsolute(path: string): boolean;
    export function normalize(path: string): string;
    export function join(...paths: string[]): string;
    export function resolve(...paths: string[]): string;
    export function relative(from: string, to: string): string;
    export function dirname(path: string): string;
    export function basename(path: string, suffix?: string): string;
    export function extname(path: string): string;
    export function parse(path: string): ParsedPath;
    export function format(path: Partial<ParsedPath>): string;
    export function toNamespacedPath(path: string): string;
    export default posix;
}

declare module "path" {
    export * from "node:path";
    export { default } from "node:path";
}

declare module "node:path/posix" {
    export * from "node:path";
    export { default } from "node:path";
}

declare module "path/posix" {
    export * from "node:path";
    export { default } from "node:path";
}

declare module "node:util" {
    export interface InspectOptions {
        showHidden?: boolean;
        /** How many levels of nested objects are written; null for all. */
        depth?: number | null;
        customInspect?: boolean;
        maxArrayLength?: number | null;
        maxStringLength?: number | null;
        breakLength?: number;
        compact?: boolean | number;
        sorted?: boolean;
        getters?: boolean;
    }

    export const inspect: {
        (value: unknown, options?: InspectOptions): string;
        /** The method of an object that says how it is inspected. */
        readonly custom: unique symbol;
        defaultOptions: InspectOptions;
    };
    export function format(format?: unknown, ...args: unknown[]): string;
    export function formatWithOptions(options: InspectOptions, format?: unknown, ...args: unknown[]): string;
    export const promisify: {
        /** A function whose last parameter is a callback, as a function of the others that returns a promise. */
        <A extends unknown[], T>(original: (...args: [...A, (error: any, value: T) => void]) => void): (...args: A) => Promise<T>;
        (original: Function): (...args: any[]) => Promise<any>;
        readonly custom: unique symbol;
    };
    export function callbackify(original: (...args: any[]) => Promise<any>): (...args: any[]) => void;
    export function inherits(constructor: Function, parent: Function): void;
    export function deprecate<T extends Function>(original: T, message: string, code?: string): T;
    export function debuglog(section: string): ((format: unknown, ...args: unknown[]) => void) & { enabled: boolean };
    export function isDeepStrictEqual(a: unknown, b: unknown): boolean;
    export function stripVTControlCharacters(text: string): string;
    export function toUSVString(text: string): string;
    export const types: {
        isAnyArrayBuffer(value: unknown): value is ArrayBuffer | SharedArrayBuffer;
        isArrayBuffer(value: unknown): value is ArrayBuffer;
        isArrayBufferView(value: unknown): value is ArrayBufferView;
        isAsyncFunction(value: unknown): boolean;
        isBigInt64Array(value: unknown): value is BigInt64Array;
        isBigUint64Array(value: unknown): value is BigUint64Array;
        isBoxedPrimitive(value: unknown): boolean;
        isDataView(value: unknown): value is DataView;
        isDate(value: unknown): value is Date;
        isFloat32Array(value: unknown): value is Float32Array;
        isFloat64Array(value: unknown): value is Float64Array;
        isGeneratorFunction(value: unknown): boolean;
        isGeneratorObject(value: unknown): boolean;
        isInt8Array(value: unknown): value is Int8Array;
        isInt16Array(value: unknown): value is Int16Array;
        isInt32Array(value: unknown): value is Int32Array;
        isMap(value: unknown): value is Map<unknown, unknown>;
        isNativeError(value: unknown): value is Error;
        isPromise(value: unknown): value is Promise<unknown>;
        isRegExp(value: unknown): value is RegExp;
        isSet(value: unknown): value is Set<unknown>;
        isSharedArrayBuffer(value: unknown): value is SharedArrayBuffer;
        isTypedArray(value: unknown): boolean;
        isUint8Array(value: unknown): value is Uint8Array;
        isUint8ClampedArray(value: unknown): value is Uint8ClampedArray;
        isUint16Array(value: unknown): value is Uint16Array;
        isUint32Array(value: unknown): value is Uint32Array;
        isWeakMap(value: unknown): value is WeakMap<object, unknown>;
        isWeakSet(value: unknown): value is WeakSet<object>;
    };
    export const TextEncoder: typeof globalThis.TextEncoder;
    export const TextDecoder: typeof globalThis.TextDecoder;
    const module: {
        inspect: typeof inspect; format: typeof format; formatWithOptions: typeof formatWithOptions; promisify: typeof promisify; callbackify: typeof callbackify;
        inherits: typeof inherits; deprecate: typeof deprecate; debuglog: typeof debuglog; isDeepStrictEqual: typeof isDeepStrictEqual; types: typeof types;
        stripVTControlCharacters: typeof stripVTControlCharacters; toUSVString: typeof toUSVString; TextEncoder: typeof TextEncoder;
        TextDecoder: typeof TextDecoder;
    };
    export default module;
}

declare module "util" {
    export * from "node:util";
    export { default } from "node:util";
}

declare module "node:assert" {
    type Expected = RegExp | Function | object | Error;

    export class AssertionError extends Error {
        constructor(options: { message?: string; actual?: unknown; expected?: unknown; operator?: string });
        readonly code: "ERR_ASSERTION";
        actual: unknown;
        expected: unknown;
        operator: string;
        generatedMessage: boolean;
    }

    export function ok(value: unknown, message?: string | Error): asserts value;
    export function equal(actual: unknown, expected: unknown, message?: string | Error): void;
    export function notEqual(actual: unknown, expected: unknown, message?: string | Error): void;
    export function strictEqual<T>(actual: unknown, expected: T, message?: string | Error): asserts actual is T;
    export function notStrictEqual(actual: unknown, expected: unknown, message?: string | Error): void;
    export function deepEqual(actual: unknown, expected: unknown, message?: string | Error): void;
    export function notDeepEqual(actual: unknown, expected: unknown, message?: string | Error): void;
    export function deepStrictEqual<T>(actual: unknown, expected: T, message?: string | Error): asserts actual is T;
    export function notDeepStrictEqual(actual: unknown, expected: unknown, message?: string | Error): void;
    export function fail(message?: string | Error): never;
    export function ifError(value: unknown): asserts value is null | undefined;
    export function match(text: string, pattern: RegExp, message?: string | Error): void;
    export function doesNotMatch(text: string, pattern: RegExp, message?: string | Error): void;
    export function throws(block: () => unknown, message?: string | Error): void;
    export function throws(block: () => unknown, expected: Expected, message?: string | Error): void;
    export function doesNotThrow(block: () => unknown, message?: string | Error): void;
    export function doesNotThrow(block: () => unknown, expected: Expected, message?: string | Error): void;
    export function rejects(block: (() => Promise<unknown>) | Promise<unknown>, message?: string | Error): Promise<void>;
    export function rejects(block: (() => Promise<unknown>) | Promise<unknown>, expected: Expected, message?: string | Error): Promise<void>;
    export function doesNotReject(block: (() => Promise<unknown>) | Promise<unknown>, message?: string | Error): Promise<void>;
    export function doesNotReject(block: (() => Promise<unknown>) | Promise<unknown>, expected: Expected, message?: string | Error): Promise<void>;

    interface Assert {
        (value: unknown, message?: string | Error): asserts value;
        AssertionError: typeof AssertionError;
        ok: typeof ok;
        equal: typeof equal;
        notEqual: typeof notEqual;
        strictEqual: typeof strictEqual;
        notStrictEqual: typeof notStrictEqual;
        deepEqual: typeof deepEqual;
        notDeepEqual: typeof notDeepEqual;
        deepStrictEqual: typeof deepStrictEqual;
        notDeepStrictEqual: typeof notDeepStrictEqual;
        fail: typeof fail;
        ifError: typeof ifError;
        match: typeof match;
        doesNotMatch: typeof doesNotMatch;
        throws: typeof throws;
        doesNotThrow: typeof doesNotThrow;
        rejects: typeof rejects;
        doesNotReject: typeof doesNotReject;
        /** The assertions, with those that compare loosely replaced by the strict ones. */
        strict: Assert;
    }

    export const strict: Assert;
    const assert: Assert;
    export default assert;
}

declare module "assert" {
    export * from "node:assert";
    export { default } from "node:assert";
}

declare module "node:assert/strict" {
    export * from "node:assert";
    import { strict } from "node:assert";
    export default strict;
}

declare module "assert/strict" {
    export * from "node:assert/strict";
    export { default } from "node:assert/strict";
}
