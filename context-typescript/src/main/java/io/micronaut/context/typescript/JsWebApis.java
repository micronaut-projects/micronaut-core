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

import io.micronaut.core.annotation.Internal;

/**
 * The web APIs an event loop defines because GraalJS, an engine without a browser around it, does not: events, the
 * signal that tells of an abort, the clock of {@code performance}, and the encoder and decoder of text as UTF-8,
 * which is how TypeScript makes bytes of a string, and the random values of {@code crypto}, which packages that make
 * identifiers ask for. Packages written for any JavaScript run time
 * expect them as they load; an assertion library announces its plugins with events, and a test runner tells a test
 * of its timeout through a signal.
 *
 * <p>Each is defined only where it is missing, so an engine that gains one keeps its own. They follow the standards
 * as far as code that runs outside a document needs: an event has no path to travel, and a listener is a function or
 * an object with {@code handleEvent}.</p>
 */
@Internal
final class JsWebApis {

    /**
     * A function that defines the APIs on the global object. It takes what returns the milliseconds since the
     * context was created, with fractions, what gives the bytes of a text in UTF-8, what reads such bytes, what tells
     * whether a value is an object of the host, which has no structured clone, and what gives a number of bytes from a
     * generator of random numbers fit for cryptography.
     */
    static final String SOURCE = """
        (function (elapsed, encode, decode, foreign, random) {
            if (typeof globalThis.DOMException === "undefined") {
                globalThis.DOMException = class DOMException extends Error {
                    constructor(message = "", name = "Error") {
                        super(message);
                        this.name = name;
                    }
                };
            }

            if (typeof globalThis.Event === "undefined") {
                globalThis.Event = class Event {
                    #stopped = false;

                    constructor(type, init = {}) {
                        this.type = String(type);
                        this.bubbles = Boolean(init.bubbles);
                        this.cancelable = Boolean(init.cancelable);
                        this.defaultPrevented = false;
                        this.target = null;
                        this.currentTarget = null;
                        this.timeStamp = elapsed();
                    }

                    preventDefault() {
                        if (this.cancelable) {
                            this.defaultPrevented = true;
                        }
                    }

                    stopPropagation() {
                    }

                    stopImmediatePropagation() {
                        this.#stopped = true;
                    }

                    get cancelBubble() {
                        return this.#stopped;
                    }
                };
            }

            if (typeof globalThis.EventTarget === "undefined") {
                globalThis.EventTarget = class EventTarget {
                    #listeners = new Map();

                    addEventListener(type, listener, options) {
                        if (!listener) {
                            return;
                        }
                        const registered = this.#listeners.get(type) || [];
                        if (!registered.some((entry) => entry.listener === listener)) {
                            const once = typeof options === "object" && options !== null && Boolean(options.once);
                            registered.push({ listener, once });
                            this.#listeners.set(type, registered);
                            const signal = typeof options === "object" && options !== null ? options.signal : undefined;
                            if (signal) {
                                signal.addEventListener("abort", () => this.removeEventListener(type, listener), { once: true });
                            }
                        }
                    }

                    removeEventListener(type, listener) {
                        const registered = this.#listeners.get(type) || [];
                        this.#listeners.set(type, registered.filter((entry) => entry.listener !== listener));
                    }

                    dispatchEvent(event) {
                        event.target = this;
                        event.currentTarget = this;
                        for (const entry of [...(this.#listeners.get(event.type) || [])]) {
                            if (entry.once) {
                                this.removeEventListener(event.type, entry.listener);
                            }
                            if (typeof entry.listener === "function") {
                                entry.listener.call(this, event);
                            } else {
                                entry.listener.handleEvent(event);
                            }
                            if (event.cancelBubble) {
                                break;
                            }
                        }
                        event.currentTarget = null;
                        return !event.defaultPrevented;
                    }
                };
            }

            if (typeof globalThis.AbortController === "undefined") {
                const abort = (signal, reason) => {
                    if (signal.aborted) {
                        return;
                    }
                    signal.aborted = true;
                    signal.reason = reason === undefined ? new DOMException("This operation was aborted", "AbortError") : reason;
                    const event = new Event("abort");
                    if (typeof signal.onabort === "function") {
                        signal.onabort(event);
                    }
                    signal.dispatchEvent(event);
                };

                globalThis.AbortSignal = class AbortSignal extends EventTarget {
                    aborted = false;
                    reason = undefined;
                    onabort = null;

                    throwIfAborted() {
                        if (this.aborted) {
                            throw this.reason;
                        }
                    }

                    static abort(reason) {
                        const signal = new AbortSignal();
                        abort(signal, reason);
                        return signal;
                    }

                    static timeout(milliseconds) {
                        const signal = new AbortSignal();
                        setTimeout(() => abort(signal, new DOMException("The operation timed out", "TimeoutError")), milliseconds);
                        return signal;
                    }
                };

                globalThis.AbortController = class AbortController {
                    signal = new AbortSignal();

                    abort(reason) {
                        abort(this.signal, reason);
                    }
                };
            }

            if (typeof globalThis.TextEncoder === "undefined") {
                globalThis.TextEncoder = class TextEncoder {
                    get encoding() {
                        return "utf-8";
                    }

                    encode(text = "") {
                        return Uint8Array.from(encode(String(text)));
                    }
                };
            }

            if (typeof globalThis.TextDecoder === "undefined") {
                globalThis.TextDecoder = class TextDecoder {
                    constructor(label = "utf-8") {
                        if (!/^(utf-?8|unicode-1-1-utf-8)$/i.test(String(label))) {
                            throw new RangeError("TextDecoder decodes UTF-8 only: " + label);
                        }
                    }

                    get encoding() {
                        return "utf-8";
                    }

                    decode(input) {
                        if (input === undefined) {
                            return "";
                        }
                        // a buffer or a view of one is read as bytes; the bytes of Java are taken as they are
                        const bytes = input instanceof ArrayBuffer ? new Uint8Array(input)
                            : ArrayBuffer.isView(input) ? new Uint8Array(input.buffer, input.byteOffset, input.byteLength) : input;
                        return decode(bytes);
                    }
                };
            }

            // Base64 of a string whose characters are bytes, as a browser has it: a character above 255, or text
            // that is no Base64, is an InvalidCharacterError
            const BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            const invalid = (message) => new DOMException(message, "InvalidCharacterError");
            if (typeof globalThis.btoa === "undefined") {
                globalThis.btoa = (data) => {
                    const text = String(data);
                    let out = "";
                    for (let i = 0; i < text.length; i += 3) {
                        const codes = [text.charCodeAt(i), text.charCodeAt(i + 1), text.charCodeAt(i + 2)];
                        for (const code of codes) {
                            if (code > 255) {
                                throw invalid("btoa takes characters of one byte each");
                            }
                        }
                        const triple = (codes[0] << 16) | ((codes[1] || 0) << 8) | (codes[2] || 0);
                        out += BASE64[(triple >> 18) & 63] + BASE64[(triple >> 12) & 63]
                            + (i + 1 < text.length ? BASE64[(triple >> 6) & 63] : "=") + (i + 2 < text.length ? BASE64[triple & 63] : "=");
                    }
                    return out;
                };
            }
            if (typeof globalThis.atob === "undefined") {
                globalThis.atob = (data) => {
                    let text = String(data).replace(/[\\t\\n\\f\\r ]/g, "");
                    if (text.length % 4 === 0) {
                        text = text.replace(/==?$/, "");
                    }
                    if (text.length % 4 === 1 || /[^A-Za-z0-9+/]/.test(text)) {
                        throw invalid("atob takes Base64");
                    }
                    let out = "";
                    let bits = 0;
                    let count = 0;
                    for (const character of text) {
                        bits = (bits << 6) | BASE64.indexOf(character);
                        count += 6;
                        if (count >= 8) {
                            count -= 8;
                            out += String.fromCharCode((bits >> count) & 255);
                        }
                    }
                    return out;
                };
            }

            // a copy as the structured clone of a browser makes it: cycles and shared objects stay so, an instance of a
            // class becomes a plain object, and a function, a symbol or an object of the host is a DataCloneError
            if (typeof globalThis.structuredClone === "undefined") {
                const ERRORS = { Error, EvalError, RangeError, ReferenceError, SyntaxError, TypeError, URIError };
                const uncloneable = (what) => new DOMException(what + " could not be cloned", "DataCloneError");
                const clone = (value, seen) => {
                    const type = typeof value;
                    if (type === "function" || type === "symbol") {
                        throw uncloneable("A " + type);
                    }
                    if (value === null || type !== "object") {
                        return value;
                    }
                    if (seen.has(value)) {
                        return seen.get(value);
                    }
                    if (foreign(value)) {
                        throw uncloneable("An object of Java");
                    }
                    const tag = Object.prototype.toString.call(value);
                    let copy;
                    let members = false;
                    switch (tag) {
                        case "[object Boolean]":
                        case "[object Number]":
                        case "[object String]":
                        case "[object BigInt]":
                            copy = Object(value.valueOf());
                            break;
                        case "[object Date]":
                            copy = new Date(value.getTime());
                            break;
                        case "[object RegExp]":
                            copy = new RegExp(value.source, value.flags);
                            break;
                        case "[object ArrayBuffer]":
                            copy = value.slice(0);
                            break;
                        case "[object Map]":
                            copy = new Map();
                            seen.set(value, copy);
                            for (const [key, entry] of value) {
                                copy.set(clone(key, seen), clone(entry, seen));
                            }
                            return copy;
                        case "[object Set]":
                            copy = new Set();
                            seen.set(value, copy);
                            for (const entry of value) {
                                copy.add(clone(entry, seen));
                            }
                            return copy;
                        case "[object Error]": {
                            const Type = Object.hasOwn(ERRORS, value.name) ? ERRORS[value.name] : Error;
                            copy = new Type(String(value.message));
                            seen.set(value, copy);
                            if (Object.hasOwn(value, "cause")) {
                                copy.cause = clone(value.cause, seen);
                            }
                            return copy;
                        }
                        case "[object Array]":
                            copy = new Array(value.length);
                            members = true;
                            break;
                        case "[object Object]":
                            copy = {};
                            members = true;
                            break;
                        default:
                            if (ArrayBuffer.isView(value)) {
                                const buffer = clone(value.buffer, seen);
                                copy = value instanceof DataView ? new DataView(buffer, value.byteOffset, value.byteLength)
                                    : new value.constructor(buffer, value.byteOffset, value.length);
                                break;
                            }
                            throw uncloneable(tag);
                    }
                    seen.set(value, copy);
                    if (members) {
                        for (const key of Object.keys(value)) {
                            copy[key] = clone(value[key], seen);
                        }
                    }
                    return copy;
                };
                globalThis.structuredClone = (value, options) => {
                    if (options !== undefined && options !== null && options.transfer !== undefined && [...options.transfer].length > 0) {
                        throw uncloneable("A transfer");
                    }
                    return clone(value, new Map());
                };
            }

            // The random values of the Web Crypto API, as a browser has them; crypto.subtle, which signs and encrypts,
            // is left out, so a package that needs it sees that it is missing
            if (typeof globalThis.crypto === "undefined") {
                const INTEGERS = [Int8Array, Uint8Array, Uint8ClampedArray, Int16Array, Uint16Array, Int32Array, Uint32Array, BigInt64Array, BigUint64Array];
                const fill = (length) => Uint8Array.from(random(length));
                globalThis.crypto = {
                    getRandomValues(array) {
                        if (!INTEGERS.some((type) => array instanceof type)) {
                            throw new DOMException("Only an array of integers is filled with random values", "TypeMismatchError");
                        }
                        if (array.byteLength > 65536) {
                            throw new DOMException("At most 65536 bytes are filled at a time, not " + array.byteLength, "QuotaExceededError");
                        }
                        new Uint8Array(array.buffer, array.byteOffset, array.byteLength).set(fill(array.byteLength));
                        return array;
                    },
                    randomUUID() {
                        const bytes = fill(16);
                        // version 4, of random bits, and the variant of RFC 9562
                        bytes[6] = (bytes[6] & 0x0f) | 0x40;
                        bytes[8] = (bytes[8] & 0x3f) | 0x80;
                        const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
                        return hex.slice(0, 8) + "-" + hex.slice(8, 12) + "-" + hex.slice(12, 16) + "-" + hex.slice(16, 20) + "-" + hex.slice(20);
                    }
                };
            }

            if (typeof globalThis.performance === "undefined") {
                globalThis.performance = { timeOrigin: Date.now() - elapsed(), now: () => elapsed() };
            }
        })
        """;

    private JsWebApis() {
    }
}
