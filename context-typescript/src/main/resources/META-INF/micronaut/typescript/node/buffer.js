// The module node:buffer, written for this run time: Buffer is a Uint8Array with the methods of Node.js that read
// and write text and numbers. What Node.js has and this module has not throws an error that says so.
const unsupported = (name) => {
    throw new Error("node:buffer has no " + name + " in Micronaut: the module is a subset written for the run time, and there is no Node.js");
};

export const kMaxLength = 2 ** 31 - 1;
export const kStringMaxLength = 2 ** 30 - 2;
export const constants = { MAX_LENGTH: kMaxLength, MAX_STRING_LENGTH: kStringMaxLength };
export let INSPECT_MAX_BYTES = 50;

const ENCODINGS = {
    "utf8": "utf8", "utf-8": "utf8", "hex": "hex", "base64": "base64", "base64url": "base64url", "latin1": "latin1", "binary": "latin1",
    "ascii": "ascii", "utf16le": "utf16le", "utf-16le": "utf16le", "ucs2": "utf16le", "ucs-2": "utf16le"
};

const encodingOf = (encoding) => {
    if (encoding === undefined || encoding === null) {
        return "utf8";
    }
    const known = ENCODINGS[String(encoding).toLowerCase()];
    if (known === undefined) {
        throw Object.assign(new TypeError("Unknown encoding: " + encoding), { code: "ERR_UNKNOWN_ENCODING" });
    }
    return known;
};

const BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
const BASE64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
const BASE64_VALUES = new Int8Array(128).fill(-1);
for (let i = 0; i < 64; i++) {
    BASE64_VALUES[BASE64.charCodeAt(i)] = i;
    BASE64_VALUES[BASE64_URL.charCodeAt(i)] = i;
}

const encoder = new TextEncoder();
// a decoder that is not told of a stream keeps nothing from one call to the next, so one of each kind serves every call
const utf8Decoder = new TextDecoder("utf-8", { ignoreBOM: true });
const strictDecoder = new TextDecoder("utf-8", { fatal: true });

// The bytes of a text in an encoding
const encode = (text, encoding) => {
    switch (encoding) {
        case "utf8":
            return encoder.encode(text.toWellFormed());
        case "hex": {
            const bytes = new Uint8Array(text.length >>> 1);
            for (let i = 0; i < bytes.length; i++) {
                const pair = text.slice(2 * i, 2 * i + 2);
                if (!/^[0-9a-fA-F]{2}$/.test(pair)) {
                    // as Node.js, what precedes the first pair that is no hex
                    return bytes.subarray(0, i);
                }
                bytes[i] = Number.parseInt(pair, 16);
            }
            return bytes;
        }
        case "base64":
        case "base64url": {
            // either alphabet is read, and what is neither is passed over, as Node.js does
            const values = [];
            for (let i = 0; i < text.length; i++) {
                const code = text.charCodeAt(i);
                if (code === 61) {
                    break;
                }
                const value = code < 128 ? BASE64_VALUES[code] : -1;
                if (value >= 0) {
                    values.push(value);
                }
            }
            const bytes = new Uint8Array(Math.floor(values.length * 3 / 4));
            let bits = 0;
            let count = 0;
            let at = 0;
            for (const value of values) {
                bits = (bits << 6) | value;
                count += 6;
                if (count >= 8) {
                    count -= 8;
                    bytes[at++] = (bits >> count) & 0xff;
                }
            }
            return bytes;
        }
        case "latin1":
        case "ascii": {
            const bytes = new Uint8Array(text.length);
            for (let i = 0; i < text.length; i++) {
                bytes[i] = text.charCodeAt(i) & 0xff;
            }
            return bytes;
        }
        default: {
            const bytes = new Uint8Array(text.length * 2);
            for (let i = 0; i < text.length; i++) {
                const code = text.charCodeAt(i);
                bytes[2 * i] = code & 0xff;
                bytes[2 * i + 1] = code >> 8;
            }
            return bytes;
        }
    }
};

// The text of bytes in an encoding
const decode = (bytes, encoding) => {
    switch (encoding) {
        case "utf8":
            return utf8Decoder.decode(bytes);
        case "hex": {
            let text = "";
            for (let i = 0; i < bytes.length; i++) {
                text += bytes[i].toString(16).padStart(2, "0");
            }
            return text;
        }
        case "base64":
        case "base64url": {
            const alphabet = encoding === "base64" ? BASE64 : BASE64_URL;
            let text = "";
            for (let i = 0; i < bytes.length; i += 3) {
                const triple = (bytes[i] << 16) | ((bytes[i + 1] ?? 0) << 8) | (bytes[i + 2] ?? 0);
                text += alphabet[(triple >> 18) & 63] + alphabet[(triple >> 12) & 63];
                if (i + 1 < bytes.length) {
                    text += alphabet[(triple >> 6) & 63];
                }
                if (i + 2 < bytes.length) {
                    text += alphabet[triple & 63];
                }
            }
            if (encoding === "base64") {
                text += "=".repeat((3 - bytes.length % 3) % 3);
            }
            return text;
        }
        case "latin1":
        case "ascii": {
            const mask = encoding === "ascii" ? 0x7f : 0xff;
            let text = "";
            for (let i = 0; i < bytes.length; i += 4096) {
                text += String.fromCharCode(...Array.from(bytes.subarray(i, i + 4096), (byte) => byte & mask));
            }
            return text;
        }
        default: {
            let text = "";
            for (let i = 0; i + 1 < bytes.length; i += 2) {
                text += String.fromCharCode(bytes[i] | (bytes[i + 1] << 8));
            }
            return text;
        }
    }
};

const range = (value, name, least, most) => {
    if (typeof value !== "number") {
        throw Object.assign(new TypeError("The \"" + name + "\" argument must be of type number. Received " + (value === null ? "null" : typeof value)), { code: "ERR_INVALID_ARG_TYPE" });
    }
    if (!Number.isInteger(value) || value < least || value > most) {
        throw Object.assign(new RangeError("The value of \"" + name + "\" is out of range. It must be >= " + least + " and <= " + most + ". Received " + value),
            { code: "ERR_OUT_OF_RANGE" });
    }
    return value;
};

// one DataView over the whole of each ArrayBuffer, which a number is read from at the offset of the Buffer in it,
// rather than a new one for each number: one that is not given a length follows a buffer that grows
const views = new WeakMap();
const view = (buffer) => {
    let made = views.get(buffer.buffer);
    if (made === undefined) {
        made = new DataView(buffer.buffer);
        views.set(buffer.buffer, made);
    }
    return made;
};
const bytesOf = (value, encoding) => typeof value === "string" ? encode(value, encodingOf(encoding))
    : value instanceof Uint8Array ? value : ArrayBuffer.isView(value) ? new Uint8Array(value.buffer, value.byteOffset, value.byteLength) : null;

export class Buffer extends Uint8Array {
    static poolSize = 8192;

    static from(value, encodingOrOffset = undefined, length = undefined) {
        if (typeof value === "string") {
            return wrap(encode(value, encodingOf(encodingOrOffset)));
        }
        if (value instanceof ArrayBuffer || (typeof SharedArrayBuffer !== "undefined" && value instanceof SharedArrayBuffer)) {
            // a view of the buffer, and no copy
            return new Buffer(value, encodingOrOffset ?? 0, length ?? value.byteLength - (encodingOrOffset ?? 0));
        }
        if (ArrayBuffer.isView(value)) {
            // a typed array is copied element by element, each cut to a byte, as an array is
            return wrap(value instanceof Uint8Array ? value.slice() : value instanceof DataView ? new Uint8Array(value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength))
                : Uint8Array.from(value));
        }
        if (value !== null && typeof value === "object") {
            if (value.type === "Buffer" && Array.isArray(value.data)) {
                return wrap(Uint8Array.from(value.data));
            }
            if (typeof value.length === "number" || typeof value[Symbol.iterator] === "function") {
                return wrap(Uint8Array.from(value, (element) => Number(element) & 0xff));
            }
            const primitive = typeof value.valueOf === "function" ? value.valueOf() : value;
            if (primitive !== value && (typeof primitive === "string" || typeof primitive === "object")) {
                return Buffer.from(primitive, encodingOrOffset, length);
            }
        }
        throw Object.assign(new TypeError("The first argument must be of type string or an instance of Buffer, ArrayBuffer, or Array or an Array-like Object. Received "
            + (value === null ? "null" : typeof value)), { code: "ERR_INVALID_ARG_TYPE" });
    }

    static of(...elements) {
        return wrap(Uint8Array.of(...elements));
    }

    static alloc(size, fill = undefined, encoding = undefined) {
        const buffer = new Buffer(range(size, "size", 0, kMaxLength));
        return fill === undefined || fill === 0 ? buffer : buffer.fill(fill, 0, size, encoding);
    }

    static allocUnsafe(size) {
        return new Buffer(range(size, "size", 0, kMaxLength));
    }

    static allocUnsafeSlow(size) {
        return new Buffer(range(size, "size", 0, kMaxLength));
    }

    static isBuffer(value) {
        return value instanceof Buffer;
    }

    static isEncoding(encoding) {
        return typeof encoding === "string" && ENCODINGS[encoding.toLowerCase()] !== undefined;
    }

    static byteLength(value, encoding = undefined) {
        if (typeof value === "string") {
            return encode(value, encodingOf(encoding)).length;
        }
        if (ArrayBuffer.isView(value) || value instanceof ArrayBuffer) {
            return value.byteLength;
        }
        throw Object.assign(new TypeError("The \"string\" argument must be of type string or an instance of Buffer or ArrayBuffer"), { code: "ERR_INVALID_ARG_TYPE" });
    }

    static concat(list, totalLength = undefined) {
        if (!Array.isArray(list)) {
            throw Object.assign(new TypeError("The \"list\" argument must be an instance of Array"), { code: "ERR_INVALID_ARG_TYPE" });
        }
        const length = totalLength ?? list.reduce((sum, part) => sum + part.length, 0);
        const buffer = Buffer.alloc(length);
        let offset = 0;
        for (const part of list) {
            if (!(part instanceof Uint8Array)) {
                throw Object.assign(new TypeError("The \"list\" argument must hold instances of Buffer or Uint8Array"), { code: "ERR_INVALID_ARG_TYPE" });
            }
            if (offset >= length) {
                break;
            }
            const taken = part.length > length - offset ? part.subarray(0, length - offset) : part;
            buffer.set(taken, offset);
            offset += taken.length;
        }
        return buffer;
    }

    static compare(a, b) {
        if (!(a instanceof Uint8Array) || !(b instanceof Uint8Array)) {
            throw Object.assign(new TypeError("The arguments must be instances of Buffer or Uint8Array"), { code: "ERR_INVALID_ARG_TYPE" });
        }
        const shared = Math.min(a.length, b.length);
        for (let i = 0; i < shared; i++) {
            if (a[i] !== b[i]) {
                return a[i] < b[i] ? -1 : 1;
            }
        }
        return a.length < b.length ? -1 : a.length > b.length ? 1 : 0;
    }

    get parent() {
        return this.buffer;
    }

    get offset() {
        return this.byteOffset;
    }

    toString(encoding = undefined, start = 0, end = this.length) {
        const from = Math.max(0, Math.min(this.length, Math.trunc(start) || 0));
        const to = Math.max(from, Math.min(this.length, end === undefined ? this.length : Math.trunc(end) || 0));
        return decode(this.subarray(from, to), encodingOf(encoding));
    }

    toLocaleString(encoding = undefined, start = 0, end = this.length) {
        return this.toString(encoding, start, end);
    }

    toJSON() {
        return { type: "Buffer", data: Array.from(this) };
    }

    equals(other) {
        if (!(other instanceof Uint8Array)) {
            throw Object.assign(new TypeError("The \"otherBuffer\" argument must be an instance of Buffer or Uint8Array"), { code: "ERR_INVALID_ARG_TYPE" });
        }
        return this === other || Buffer.compare(this, other) === 0;
    }

    compare(target, targetStart = 0, targetEnd = target.length, sourceStart = 0, sourceEnd = this.length) {
        return Buffer.compare(this.subarray(sourceStart, sourceEnd), target.subarray(targetStart, targetEnd));
    }

    copy(target, targetStart = 0, sourceStart = 0, sourceEnd = this.length) {
        if (!(target instanceof Uint8Array)) {
            throw Object.assign(new TypeError("The \"target\" argument must be an instance of Buffer or Uint8Array"), { code: "ERR_INVALID_ARG_TYPE" });
        }
        const end = Math.min(sourceEnd, this.length, sourceStart + Math.max(0, target.length - targetStart));
        if (end <= sourceStart) {
            return 0;
        }
        target.set(this.subarray(sourceStart, end), targetStart);
        return end - sourceStart;
    }

    // a view of the same bytes, as in Node.js, and no copy as the slice of a Uint8Array is
    slice(start = 0, end = this.length) {
        return this.subarray(start, end);
    }

    write(text, offset = undefined, length = undefined, encoding = undefined) {
        if (typeof text !== "string") {
            throw Object.assign(new TypeError("The \"string\" argument must be of type string"), { code: "ERR_INVALID_ARG_TYPE" });
        }
        let at = offset;
        let most = length;
        let named = encoding;
        if (typeof at === "string") {
            named = at;
            at = 0;
            most = undefined;
        } else if (typeof most === "string") {
            named = most;
            most = undefined;
        }
        at = at ?? 0;
        range(at, "offset", 0, this.length);
        const room = Math.min(most ?? this.length - at, this.length - at);
        const kind = encodingOf(named);
        let bytes = encode(text, kind);
        if (bytes.length > room) {
            bytes = bytes.subarray(0, room);
            if (kind === "utf8") {
                // no part of a character is written
                let cut = bytes.length;
                while (cut > 0 && (bytes[cut - 1] & 0xc0) === 0x80) {
                    cut--;
                }
                if (cut > 0) {
                    const lead = bytes[cut - 1];
                    const needed = lead >= 0xf0 ? 4 : lead >= 0xe0 ? 3 : lead >= 0xc0 ? 2 : 1;
                    bytes = bytes.subarray(0, bytes.length - (cut - 1) >= needed ? bytes.length : cut - 1);
                }
            } else if (kind === "utf16le") {
                bytes = bytes.subarray(0, bytes.length & ~1);
            }
        }
        this.set(bytes, at);
        return bytes.length;
    }

    fill(value, offset = 0, end = this.length, encoding = undefined) {
        let from = offset;
        let to = end;
        let named = encoding;
        if (typeof from === "string") {
            named = from;
            from = 0;
            to = this.length;
        } else if (typeof to === "string") {
            named = to;
            to = this.length;
        }
        range(from, "offset", 0, this.length);
        range(to, "end", 0, this.length);
        if (typeof value === "string" || value instanceof Uint8Array) {
            const bytes = bytesOf(value, named);
            if (bytes.length === 0) {
                if (typeof value === "string" && value.length > 0) {
                    throw Object.assign(new TypeError("The argument 'value' is invalid. Received '" + value + "'"), { code: "ERR_INVALID_ARG_VALUE" });
                }
                super.fill(0, from, to);
            } else {
                for (let i = from; i < to; i++) {
                    this[i] = bytes[(i - from) % bytes.length];
                }
            }
            return this;
        }
        super.fill(typeof value === "boolean" ? Number(value) : Number(value) & 0xff, from, to);
        return this;
    }

    indexOf(value, byteOffset = undefined, encoding = undefined) {
        return search(this, value, byteOffset, encoding, false);
    }

    lastIndexOf(value, byteOffset = undefined, encoding = undefined) {
        return search(this, value, byteOffset, encoding, true);
    }

    includes(value, byteOffset = undefined, encoding = undefined) {
        return this.indexOf(value, byteOffset, encoding) >= 0;
    }

    swap16() {
        return swap(this, 2);
    }

    swap32() {
        return swap(this, 4);
    }

    swap64() {
        return swap(this, 8);
    }

    readUIntLE(offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(offset, "offset", 0, this.length - byteLength);
        let value = 0;
        for (let i = byteLength - 1; i >= 0; i--) {
            value = value * 256 + this[offset + i];
        }
        return value;
    }

    readUIntBE(offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(offset, "offset", 0, this.length - byteLength);
        let value = 0;
        for (let i = 0; i < byteLength; i++) {
            value = value * 256 + this[offset + i];
        }
        return value;
    }

    readIntLE(offset, byteLength) {
        const value = this.readUIntLE(offset, byteLength);
        return value >= 2 ** (8 * byteLength - 1) ? value - 2 ** (8 * byteLength) : value;
    }

    readIntBE(offset, byteLength) {
        const value = this.readUIntBE(offset, byteLength);
        return value >= 2 ** (8 * byteLength - 1) ? value - 2 ** (8 * byteLength) : value;
    }

    writeUIntLE(value, offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(offset, "offset", 0, this.length - byteLength);
        range(value, "value", 0, 2 ** (8 * byteLength) - 1);
        let left = value;
        for (let i = 0; i < byteLength; i++) {
            this[offset + i] = left % 256;
            left = Math.floor(left / 256);
        }
        return offset + byteLength;
    }

    writeUIntBE(value, offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(offset, "offset", 0, this.length - byteLength);
        range(value, "value", 0, 2 ** (8 * byteLength) - 1);
        let left = value;
        for (let i = byteLength - 1; i >= 0; i--) {
            this[offset + i] = left % 256;
            left = Math.floor(left / 256);
        }
        return offset + byteLength;
    }

    writeIntLE(value, offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(value, "value", -(2 ** (8 * byteLength - 1)), 2 ** (8 * byteLength - 1) - 1);
        return this.writeUIntLE(value < 0 ? value + 2 ** (8 * byteLength) : value, offset, byteLength);
    }

    writeIntBE(value, offset, byteLength) {
        range(byteLength, "byteLength", 1, 6);
        range(value, "value", -(2 ** (8 * byteLength - 1)), 2 ** (8 * byteLength - 1) - 1);
        return this.writeUIntBE(value < 0 ? value + 2 ** (8 * byteLength) : value, offset, byteLength);
    }

    // written as <Buffer 68 65 6c 6c 6f> where it is inspected
    [Symbol.for("nodejs.util.inspect.custom")]() {
        const shown = Array.from(this.subarray(0, INSPECT_MAX_BYTES), (byte) => byte.toString(16).padStart(2, "0")).join(" ");
        const left = this.length - INSPECT_MAX_BYTES;
        return "<Buffer" + (shown.length > 0 ? " " + shown : "") + (left > 0 ? " ... " + left + " more byte" + (left > 1 ? "s" : "") : "") + ">";
    }
}

const wrap = (bytes) => new Buffer(bytes.buffer, bytes.byteOffset, bytes.byteLength);

const swap = (buffer, width) => {
    if (buffer.length % width !== 0) {
        throw Object.assign(new RangeError("Buffer size must be a multiple of " + (8 * width) + "-bits"), { code: "ERR_INVALID_BUFFER_SIZE" });
    }
    for (let i = 0; i < buffer.length; i += width) {
        Uint8Array.prototype.reverse.call(buffer.subarray(i, i + width));
    }
    return buffer;
};

const search = (buffer, value, byteOffset, encoding, last) => {
    let offset = byteOffset;
    let named = encoding;
    if (typeof offset === "string") {
        named = offset;
        offset = undefined;
    }
    let needle;
    if (typeof value === "number") {
        needle = Uint8Array.of(value & 0xff);
    } else {
        needle = bytesOf(value, named);
        if (needle === null) {
            throw Object.assign(new TypeError("The \"value\" argument must be one of type number or string or an instance of Buffer or Uint8Array"), { code: "ERR_INVALID_ARG_TYPE" });
        }
    }
    let start = offset === undefined || Number.isNaN(Number(offset)) ? (last ? buffer.length : 0) : Math.trunc(Number(offset));
    if (start < 0) {
        start = Math.max(0, buffer.length + start);
    }
    if (needle.length === 0) {
        return Math.min(start, buffer.length);
    }
    const matches = (at) => {
        for (let i = 0; i < needle.length; i++) {
            if (buffer[at + i] !== needle[i]) {
                return false;
            }
        }
        return true;
    };
    if (last) {
        for (let at = Math.min(start, buffer.length - needle.length); at >= 0; at--) {
            if (matches(at)) {
                return at;
            }
        }
    } else {
        for (let at = start; at <= buffer.length - needle.length; at++) {
            if (matches(at)) {
                return at;
            }
        }
    }
    return -1;
};

// The numbers of a fixed width, each read and written through a DataView at an offset that is checked
const NUMBERS = [
    ["UInt8", 1, "Uint8", 0, 0xff], ["Int8", 1, "Int8", -0x80, 0x7f],
    ["UInt16", 2, "Uint16", 0, 0xffff], ["Int16", 2, "Int16", -0x8000, 0x7fff],
    ["UInt32", 4, "Uint32", 0, 0xffffffff], ["Int32", 4, "Int32", -0x80000000, 0x7fffffff],
    ["BigUInt64", 8, "BigUint64", 0n, 2n ** 64n - 1n], ["BigInt64", 8, "BigInt64", -(2n ** 63n), 2n ** 63n - 1n],
    ["Float", 4, "Float32"], ["Double", 8, "Float64"]
];
for (const [name, width, accessor, least, most] of NUMBERS) {
    for (const order of width === 1 ? [""] : ["LE", "BE"]) {
        const little = order === "LE";
        const getter = "get" + accessor;
        const setter = "set" + accessor;
        const read = function (offset = 0) {
            range(offset, "offset", 0, this.length - width);
            return view(this)[getter](this.byteOffset + offset, little);
        };
        const write = function (value, offset = 0) {
            range(offset, "offset", 0, this.length - width);
            if (least !== undefined) {
                if (typeof value !== typeof least) {
                    throw Object.assign(new TypeError("The \"value\" argument must be of type " + typeof least + ". Received " + typeof value), { code: "ERR_INVALID_ARG_TYPE" });
                }
                if (value < least || value > most) {
                    throw Object.assign(new RangeError("The value of \"value\" is out of range. It must be >= " + least + " and <= " + most + ". Received " + value),
                        { code: "ERR_OUT_OF_RANGE" });
                }
            }
            view(this)[setter](this.byteOffset + offset, value, little);
            return offset + width;
        };
        // Node.js spells the unsigned ones both ways: readUInt8 and readUint8
        for (const spelled of new Set([name, name.replace("UInt", "Uint")])) {
            Object.defineProperty(Buffer.prototype, "read" + spelled + order, { value: read, writable: true, configurable: true });
            Object.defineProperty(Buffer.prototype, "write" + spelled + order, { value: write, writable: true, configurable: true });
        }
    }
}
for (const name of ["readUIntLE", "readUIntBE", "writeUIntLE", "writeUIntBE"]) {
    Object.defineProperty(Buffer.prototype, name.replace("UInt", "Uint"), { value: Buffer.prototype[name], writable: true, configurable: true });
}
for (const name of ["asciiSlice", "base64Slice", "latin1Slice", "hexSlice", "ucs2Slice", "utf8Slice", "asciiWrite", "base64Write", "latin1Write", "hexWrite", "ucs2Write", "utf8Write"]) {
    Object.defineProperty(Buffer.prototype, name, { value: () => unsupported("Buffer.prototype." + name), writable: true, configurable: true });
}

export const SlowBuffer = () => unsupported("SlowBuffer");
export const transcode = () => unsupported("transcode");
export const resolveObjectURL = () => unsupported("resolveObjectURL");
export const isUtf8 = (bytes) => {
    try {
        strictDecoder.decode(bytes);
        return true;
    } catch {
        return false;
    }
};
export const isAscii = (bytes) => (bytes instanceof ArrayBuffer ? new Uint8Array(bytes) : bytesOf(bytes)).every((byte) => byte < 0x80);
export const atob = globalThis.atob;
export const btoa = globalThis.btoa;
export const Blob = globalThis.Blob;
export const File = globalThis.File;

export default { Buffer, SlowBuffer, transcode, resolveObjectURL, isUtf8, isAscii, atob, btoa, Blob, File, kMaxLength, kStringMaxLength, constants, INSPECT_MAX_BYTES };
