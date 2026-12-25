// The web APIs an event loop defines because GraalJS, an engine without a browser around it, does not: events, the
// signal that tells of an abort, the clock of performance, and the encoder and decoder of text as UTF-8, which is how
// TypeScript makes bytes of a string, and the random values of crypto, which packages that make identifiers ask for,
// the headers of the Fetch standard, which a client of HTTP written for any run time builds its requests with, and
// queueMicrotask.
// Packages written for any JavaScript run time expect them as they load; an assertion library announces its plugins
// with events, and a test runner tells a test of its timeout through a signal.
//
// Each is defined only where it is missing, so an engine that gains one keeps its own. They follow the standards as
// far as code that runs outside a document needs: an event has no path to travel, and a listener is a function or an
// object with handleEvent.
//
// A function that defines the APIs on the global object. It takes what returns the milliseconds since the context was
// created, with fractions, what gives the bytes of a text in UTF-8, what reads such bytes, and gives null where they
// are no UTF-8 and the second argument says to, what tells whether a value is an object of the host, which has no
// structured clone, what gives a number of bytes from a generator of random numbers fit for cryptography, and what
// reports an error that nothing catches. The bytes of Java come as a buffer of Java, which an ArrayBuffer is made over.
(function (elapsed, encode, decode, foreign, random, report) {
    // the bytes of Java in a buffer of their own, copied in one piece: an array of Java is read a byte at a time
    const fromJava = (bytes) => {
        const view = new Uint8Array(new ArrayBuffer(bytes));
        const copy = new Uint8Array(view.length);
        copy.set(view);
        return copy;
    };

    if (typeof globalThis.DOMException === "undefined") {
        globalThis.DOMException = class DOMException extends Error {
            constructor(message = "", name = "Error") {
                super(message);
                this.name = name;
            }
        };
    }

    // Whether an event goes to no further listener, which cancelBubble does not say: that is so of one whose
    // propagation is stopped too, and the other listeners of its target are still told of it. A dispatch that has
    // ended says neither of the event any more.
    let stopped = (event) => Boolean(event.cancelBubble);
    let dispatched = () => undefined;
    if (typeof globalThis.Event === "undefined") {
        globalThis.Event = class Event {
            #propagationStopped = false;
            #stopped = false;

            static {
                stopped = (event) => #stopped in event && event.#stopped;
                dispatched = (event) => {
                    if (#stopped in event) {
                        event.#propagationStopped = false;
                        event.#stopped = false;
                    }
                };
            }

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
                this.#propagationStopped = true;
            }

            stopImmediatePropagation() {
                this.#propagationStopped = true;
                this.#stopped = true;
            }

            get cancelBubble() {
                return this.#propagationStopped;
            }

            set cancelBubble(value) {
                if (value) {
                    this.#propagationStopped = true;
                }
            }
        };
    }

    // Calls a listener of an event. As the standard has it, what the listener throws is reported as any error that
    // nothing catches is, and ends neither the dispatch nor the call that dispatched the event: the listeners after it
    // are told, and controller.abort() returns.
    const tell = (target, listener, event) => {
        try {
            if (typeof listener === "function") {
                listener.call(target, event);
            } else {
                listener.handleEvent(event);
            }
        } catch (e) {
            report(e);
        }
    };

    if (typeof globalThis.EventTarget === "undefined") {
        globalThis.EventTarget = class EventTarget {
            #listeners = new Map();

            addEventListener(type, listener, options) {
                if (!listener) {
                    return;
                }
                const signal = typeof options === "object" && options !== null ? options.signal : undefined;
                // as the standard has it, a signal that is aborted already lets no listener be added
                if (signal?.aborted) {
                    return;
                }
                const registered = this.#listeners.get(type) || [];
                if (!registered.some((entry) => entry.listener === listener)) {
                    const once = typeof options === "object" && options !== null && Boolean(options.once);
                    registered.push({ listener, once, removed: false });
                    this.#listeners.set(type, registered);
                    if (signal) {
                        signal.addEventListener("abort", () => this.removeEventListener(type, listener), { once: true });
                    }
                }
            }

            removeEventListener(type, listener) {
                const kept = [];
                for (const entry of this.#listeners.get(type) || []) {
                    if (entry.listener === listener) {
                        // a dispatch that has not come to it yet passes over it
                        entry.removed = true;
                    } else {
                        kept.push(entry);
                    }
                }
                this.#listeners.set(type, kept);
            }

            dispatchEvent(event) {
                event.target = this;
                event.currentTarget = this;
                for (const entry of [...(this.#listeners.get(event.type) || [])]) {
                    if (entry.removed) {
                        continue;
                    }
                    if (entry.once) {
                        this.removeEventListener(event.type, entry.listener);
                    }
                    tell(this, entry.listener, event);
                    if (stopped(event)) {
                        break;
                    }
                }
                event.currentTarget = null;
                dispatched(event);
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
                event.target = signal;
                tell(signal, signal.onabort, event);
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

            static any(signals) {
                const all = [...signals];
                const any = new AbortSignal();
                const first = all.find((signal) => signal.aborted);
                if (first !== undefined) {
                    abort(any, first.reason);
                    return any;
                }
                // the first that is aborted aborts it, and the others are let go of
                const aborted = (event) => {
                    all.forEach((signal) => signal.removeEventListener("abort", aborted));
                    abort(any, event.target.reason);
                };
                all.forEach((signal) => signal.addEventListener("abort", aborted));
                return any;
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
                return fromJava(encode(String(text).toWellFormed()));
            }
        };
    }

    if (typeof globalThis.TextDecoder === "undefined") {
        // how many bytes at the end are the start of a character that goes on
        const incomplete = (bytes) => {
            for (let i = 1; i <= Math.min(3, bytes.length); i++) {
                const byte = bytes[bytes.length - i];
                if ((byte & 0xc0) !== 0x80) {
                    const length = byte >= 0xf0 && byte <= 0xf4 ? 4 : byte >= 0xe0 && byte < 0xf0 ? 3 : byte >= 0xc2 && byte < 0xe0 ? 2 : 1;
                    return length > i ? i : 0;
                }
            }
            return 0;
        };
        globalThis.TextDecoder = class TextDecoder {
            #fatal;
            #ignoreBOM;
            #held = new Uint8Array(0);
            #started = false;

            constructor(label = "utf-8", options = {}) {
                this.#fatal = Boolean(options?.fatal);
                this.#ignoreBOM = Boolean(options?.ignoreBOM);
                if (!/^(utf-?8|unicode-1-1-utf-8)$/i.test(String(label))) {
                    throw new RangeError("TextDecoder decodes UTF-8 only: " + label);
                }
            }

            get encoding() {
                return "utf-8";
            }

            get fatal() {
                return this.#fatal;
            }

            get ignoreBOM() {
                return this.#ignoreBOM;
            }

            decode(input, options = {}) {
                // a buffer or a view of one is read as bytes; the bytes of Java are taken as they are, but where they are
                // looked at here, which wants them unsigned
                let bytes = input === undefined ? new Uint8Array(0) : input instanceof ArrayBuffer ? new Uint8Array(input)
                    : ArrayBuffer.isView(input) ? new Uint8Array(input.buffer, input.byteOffset, input.byteLength) : input;
                const stream = Boolean(options?.stream);
                if ((stream || this.#held.length > 0) && !(bytes instanceof Uint8Array)) {
                    bytes = Uint8Array.from(bytes);
                }
                if (this.#held.length > 0) {
                    const joined = new Uint8Array(this.#held.length + bytes.length);
                    joined.set(this.#held);
                    joined.set(bytes, this.#held.length);
                    bytes = joined;
                }
                const left = stream ? incomplete(bytes) : 0;
                this.#held = left > 0 ? bytes.slice(bytes.length - left) : new Uint8Array(0);
                const whole = left > 0 ? bytes.subarray(0, bytes.length - left) : bytes;
                // Java tells where the bytes are no UTF-8 as it decodes them
                let text = decode(whole, this.#fatal);
                if (text === null) {
                    this.#held = new Uint8Array(0);
                    this.#started = false;
                    throw new TypeError("The bytes are no UTF-8");
                }
                // a mark of the order of bytes at the start says nothing in UTF-8
                if (!this.#started && !this.#ignoreBOM && text.charCodeAt(0) === 0xfeff) {
                    text = text.slice(1);
                }
                this.#started = stream && (this.#started || whole.length > 0);
                return text;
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
            let text = String(data).replace(/[\t\n\f\r ]/g, "");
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
                    // defined and not assigned: an assignment to __proto__, which data may have as a member of its own,
                    // gives the copy another prototype
                    Object.defineProperty(copy, key, { value: clone(value[key], seen), writable: true, enumerable: true, configurable: true });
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

    // The headers of the Fetch standard, which need no HTTP client: a list of names and values in the order they
    // were added, a name compared without case, and the values of one name joined with a comma where it is
    // read, but for set-cookie, whose values a comma would mangle. There is no guard, since nothing here makes
    // a request or a response whose headers cannot change.
    if (typeof globalThis.Headers === "undefined") {
        const TOKEN = /^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$/;
        const name = (value) => {
            const text = String(value);
            if (!TOKEN.test(text)) {
                throw new TypeError("Not a valid name of a header: " + text);
            }
            return text.toLowerCase();
        };
        const headerValue = (value) => {
            const text = String(value).replace(/^[\t\n\r ]+|[\t\n\r ]+$/g, "");
            if (/[\0\n\r]/.test(text) || /[^\u0000-\u00ff]/.test(text)) {
                throw new TypeError("Not a valid value of a header: " + JSON.stringify(text));
            }
            return text;
        };
        let sorted;
        class Headers {
            #list = [];
            // the pairs as they are iterated, kept until the headers change
            #sorted = null;

            static {
                // the names in order, each with its values joined, as they are iterated
                sorted = (headers) => headers.#sorted ??= pairsOf(headers);
                const pairsOf = (headers) => {
                    const names = [...new Set(headers.#list.map(([key]) => key))].sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
                    const pairs = [];
                    for (const key of names) {
                        if (key === "set-cookie") {
                            headers.#list.filter(([other]) => other === key).forEach(([, value]) => pairs.push([key, value]));
                        } else {
                            pairs.push([key, headers.get(key)]);
                        }
                    }
                    return pairs;
                };
            }

            constructor(init = undefined) {
                if (init === undefined) {
                    return;
                }
                if (typeof init !== "object" || init === null) {
                    throw new TypeError("Headers are made from headers, pairs or an object, not " + init);
                }
                if (init instanceof Headers) {
                    init.#list.forEach(([key, value]) => this.#list.push([key, value]));
                } else if (typeof init[Symbol.iterator] === "function") {
                    for (const pair of init) {
                        const entry = [...pair];
                        if (entry.length !== 2) {
                            throw new TypeError("Each pair of Headers has a name and a value");
                        }
                        this.append(entry[0], entry[1]);
                    }
                } else {
                    for (const key of Object.keys(init)) {
                        this.append(key, init[key]);
                    }
                }
            }

            append(key, value) {
                this.#list.push([name(key), headerValue(value)]);
                this.#sorted = null;
            }

            delete(key) {
                const lower = name(key);
                this.#list = this.#list.filter(([other]) => other !== lower);
                this.#sorted = null;
            }

            get(key) {
                const lower = name(key);
                const values = this.#list.filter(([other]) => other === lower).map(([, value]) => value);
                return values.length === 0 ? null : values.join(", ");
            }

            getSetCookie() {
                return this.#list.filter(([key]) => key === "set-cookie").map(([, value]) => value);
            }

            has(key) {
                const lower = name(key);
                return this.#list.some(([other]) => other === lower);
            }

            set(key, value) {
                const lower = name(key);
                const normalized = headerValue(value);
                const first = this.#list.findIndex(([other]) => other === lower);
                if (first < 0) {
                    this.#list.push([lower, normalized]);
                } else {
                    this.#list[first] = [lower, normalized];
                    this.#list = this.#list.filter(([other], index) => other !== lower || index === first);
                }
                this.#sorted = null;
            }

            forEach(callback, thisArg = undefined) {
                for (let index = 0, pairs = sorted(this); index < pairs.length; pairs = sorted(this), index++) {
                    callback.call(thisArg, pairs[index][1], pairs[index][0], this);
                }
            }

            *#pairs(select) {
                // as the standard has it, each step sees the headers as they are then
                for (let index = 0, pairs = sorted(this); index < pairs.length; pairs = sorted(this), index++) {
                    yield select(pairs[index]);
                }
            }

            entries() {
                // a pair of its own, since the pairs are kept
                return iterator(this.#pairs(([key, value]) => [key, value]));
            }

            keys() {
                return iterator(this.#pairs(([key]) => key));
            }

            values() {
                return iterator(this.#pairs(([, value]) => value));
            }

            [Symbol.iterator]() {
                return this.entries();
            }

            get [Symbol.toStringTag]() {
                return "Headers";
            }
        }
        const HeadersIterator = Object.create(Object.getPrototypeOf(Object.getPrototypeOf([][Symbol.iterator]())), {
            [Symbol.toStringTag]: { value: "Headers Iterator", configurable: true }
        });
        const iterator = (generator) => {
            const it = Object.create(HeadersIterator);
            it.next = () => generator.next();
            return it;
        };
        globalThis.Headers = Headers;
    }

    // The random values of the Web Crypto API, as a browser has them; JsCrypto adds crypto.subtle, which signs and encrypts
    if (typeof globalThis.crypto === "undefined") {
        const INTEGERS = [Int8Array, Uint8Array, Uint8ClampedArray, Int16Array, Uint16Array, Int32Array, Uint32Array, BigInt64Array, BigUint64Array];
        const fill = (length) => fromJava(random(length));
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

    // As on Node.js, what the callback throws is an uncaught error, and the rejection of no promise
    if (typeof globalThis.queueMicrotask === "undefined") {
        globalThis.queueMicrotask = (callback) => {
            if (typeof callback !== "function") {
                throw new TypeError("The \"callback\" argument of queueMicrotask must be of type function. Received " + (callback === null ? "null" : typeof callback));
            }
            Promise.resolve().then(() => {
                try {
                    callback();
                } catch (e) {
                    report(e);
                }
            });
        };
    }

    if (typeof globalThis.performance === "undefined") {
        globalThis.performance = { timeOrigin: Date.now() - elapsed(), now: () => elapsed() };
    }
})
