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
 * What the Fetch standard has beside its headers, for code that has no document around it: {@code fetch},
 * {@code Request} and {@code Response}, and what their bodies are made of, {@code ReadableStream}, {@code Blob},
 * {@code File} and {@code FormData}. A stream is read here, and JsStreams pipes it; a form is read from a body that is URL encoded, and
 * what is done where a request is redirected is configured for the HTTP client that sends it.
 *
 * <p>{@code fetch} is there where the application has an HTTP client of Micronaut, so its filters, its configuration and
 * what observes it apply to the request. Everything else is there without one.</p>
 */
@Internal
final class JsFetch {

    /**
     * A function that defines the APIs on the global object. It takes what tells whether there is an HTTP client, what
     * sends a request, what gives the bytes of a text in UTF-8, and what reads such bytes.
     */
    static final String SOURCE = """
        (function (available, send, encode, decode) {
            const BYTES = (value) => value instanceof ArrayBuffer ? new Uint8Array(value.slice(0))
                : ArrayBuffer.isView(value) ? new Uint8Array(value.buffer.slice(value.byteOffset, value.byteOffset + value.byteLength)) : null;
            const utf8 = (text) => Uint8Array.from(encode(String(text).toWellFormed()));
            const text = (bytes) => {
                const decoded = decode(bytes);
                return decoded.charCodeAt(0) === 0xfeff ? decoded.slice(1) : decoded;
            };
            const joined = (parts) => {
                const all = new Uint8Array(parts.reduce((size, part) => size + part.byteLength, 0));
                let offset = 0;
                for (const part of parts) {
                    all.set(part, offset);
                    offset += part.byteLength;
                }
                return all;
            };
            const define = (name, value) => {
                if (typeof globalThis[name] === "undefined") {
                    Object.defineProperty(globalThis, name, { value, writable: true, configurable: true, enumerable: false });
                }
            };

            // A stream that is read: a queue its source fills as it is asked to, with one reader at a time
            const controllers = new WeakMap();
            class ReadableStreamDefaultController {
                constructor(stream) {
                    controllers.set(this, stream);
                }

                get desiredSize() {
                    return state(controllers.get(this)).size();
                }

                enqueue(chunk) {
                    state(controllers.get(this)).enqueue(chunk);
                }

                close() {
                    state(controllers.get(this)).close();
                }

                error(reason) {
                    state(controllers.get(this)).fail(reason);
                }
            }

            class State {
                status = "readable";
                reason = undefined;
                queue = [];
                waiting = [];
                reader = null;
                started = false;
                pulling = false;
                again = false;
                closing = false;
                disturbed = false;
                closed = Promise.withResolvers();

                constructor(source, most) {
                    this.source = source;
                    this.most = most;
                    this.closed.promise.catch(() => undefined);
                }

                size() {
                    return this.status === "errored" ? null : this.status === "closed" ? 0 : this.most - this.queue.length;
                }

                enqueue(chunk) {
                    if (this.status !== "readable" || this.closing) {
                        throw new TypeError("A stream that is closed takes nothing more");
                    }
                    if (this.waiting.length > 0) {
                        this.waiting.shift().resolve({ value: chunk, done: false });
                    } else {
                        this.queue.push(chunk);
                    }
                    this.pull();
                }

                close() {
                    if (this.status !== "readable" || this.closing) {
                        throw new TypeError("The stream is closed");
                    }
                    this.closing = true;
                    if (this.queue.length === 0) {
                        this.finish();
                    }
                }

                finish() {
                    this.status = "closed";
                    this.waiting.splice(0).forEach((read) => read.resolve({ value: undefined, done: true }));
                    this.closed.resolve(undefined);
                }

                fail(reason) {
                    if (this.status !== "readable") {
                        return;
                    }
                    this.status = "errored";
                    this.reason = reason;
                    this.queue = [];
                    this.waiting.splice(0).forEach((read) => read.reject(reason));
                    this.closed.reject(reason);
                }

                pull() {
                    if (!this.started || this.status !== "readable" || this.closing || (this.waiting.length === 0 && this.queue.length >= this.most)) {
                        return;
                    }
                    if (this.pulling) {
                        this.again = true;
                        return;
                    }
                    if (typeof this.source.pull !== "function") {
                        return;
                    }
                    this.pulling = true;
                    let pulled;
                    try {
                        pulled = Promise.resolve(this.source.pull(this.controller));
                    } catch (e) {
                        pulled = Promise.reject(e);
                    }
                    pulled.then(() => {
                        this.pulling = false;
                        if (this.again) {
                            this.again = false;
                            this.pull();
                        }
                    }, (e) => this.fail(e));
                }

                read() {
                    this.disturbed = true;
                    if (this.status === "errored") {
                        return Promise.reject(this.reason);
                    }
                    if (this.queue.length > 0) {
                        const value = this.queue.shift();
                        if (this.closing && this.queue.length === 0) {
                            this.finish();
                        } else {
                            this.pull();
                        }
                        return Promise.resolve({ value, done: false });
                    }
                    if (this.status === "closed") {
                        return Promise.resolve({ value: undefined, done: true });
                    }
                    const read = Promise.withResolvers();
                    this.waiting.push(read);
                    this.pull();
                    return read.promise;
                }

                cancel(reason) {
                    this.disturbed = true;
                    if (this.status === "closed") {
                        return Promise.resolve(undefined);
                    }
                    if (this.status === "errored") {
                        return Promise.reject(this.reason);
                    }
                    this.queue = [];
                    this.finish();
                    try {
                        return Promise.resolve(this.source.cancel?.(reason)).then(() => undefined);
                    } catch (e) {
                        return Promise.reject(e);
                    }
                }
            }

            let state;
            class ReadableStream {
                #state;

                static {
                    state = (stream) => stream.#state;
                }

                constructor(source = {}, strategy = {}) {
                    if (source === null || typeof source !== "object") {
                        throw new TypeError("A stream reads from an object");
                    }
                    if (source.type !== undefined) {
                        throw new RangeError("A stream of the type " + source.type + " is not supported");
                    }
                    this.#state = new State(source, strategy.highWaterMark ?? 1);
                    this.#state.controller = new ReadableStreamDefaultController(this);
                    const started = source.start?.(this.#state.controller);
                    Promise.resolve(started).then(() => {
                        this.#state.started = true;
                        this.#state.pull();
                    }, (e) => this.#state.fail(e));
                }

                static from(iterable) {
                    const iterator = iterable[Symbol.asyncIterator]?.() ?? iterable[Symbol.iterator]?.();
                    if (iterator === undefined) {
                        throw new TypeError("A stream is made from what can be iterated");
                    }
                    return new ReadableStream({
                        async pull(controller) {
                            const { value, done } = await iterator.next();
                            if (done) {
                                controller.close();
                            } else {
                                controller.enqueue(await value);
                            }
                        },
                        async cancel(reason) {
                            await iterator.return?.(reason);
                        }
                    }, { highWaterMark: 0 });
                }

                get locked() {
                    return this.#state.reader !== null;
                }

                cancel(reason) {
                    return this.locked ? Promise.reject(new TypeError("A stream that has a reader is cancelled by it")) : this.#state.cancel(reason);
                }

                getReader(options = {}) {
                    if (options?.mode !== undefined) {
                        throw new TypeError("A reader of the mode " + options.mode + " is not supported");
                    }
                    return new ReadableStreamDefaultReader(this);
                }

                // Two streams that each give what this one gives
                tee() {
                    const reader = this.getReader();
                    const branches = [];
                    const left = [false, false];
                    const reasons = [];
                    const cancelled = Promise.withResolvers();
                    let reading = false;
                    const pull = async () => {
                        if (reading) {
                            return;
                        }
                        reading = true;
                        try {
                            const { value, done } = await reader.read();
                            reading = false;
                            branches.forEach((branch, i) => {
                                if (!left[i]) {
                                    if (done) {
                                        branch.close();
                                    } else {
                                        branch.enqueue(value);
                                    }
                                }
                            });
                            if (done) {
                                cancelled.resolve(undefined);
                            }
                        } catch (e) {
                            branches.forEach((branch) => branch.error(e));
                            cancelled.resolve(undefined);
                        }
                    };
                    return [0, 1].map((i) => new ReadableStream({
                        start(controller) {
                            branches[i] = controller;
                        },
                        pull,
                        cancel(reason) {
                            left[i] = true;
                            reasons[i] = reason;
                            if (left[0] && left[1]) {
                                cancelled.resolve(reader.cancel(reasons));
                            }
                            return cancelled.promise;
                        }
                    }, { highWaterMark: 0 }));
                }

                async *values(options = {}) {
                    const reader = this.getReader();
                    let ended = false;
                    try {
                        while (true) {
                            const { value, done } = await reader.read();
                            if (done) {
                                ended = true;
                                return;
                            }
                            yield value;
                        }
                    } finally {
                        if (!ended && !options?.preventCancel) {
                            await reader.cancel().catch(() => undefined);
                        }
                        reader.releaseLock();
                    }
                }

                [Symbol.asyncIterator](options) {
                    return this.values(options);
                }

                get [Symbol.toStringTag]() {
                    return "ReadableStream";
                }
            }

            class ReadableStreamDefaultReader {
                #state;
                #closed;

                constructor(stream) {
                    const read = state(stream);
                    if (read.reader !== null) {
                        throw new TypeError("The stream has a reader");
                    }
                    read.reader = this;
                    this.#state = read;
                    this.#closed = read.closed.promise;
                }

                get closed() {
                    return this.#closed;
                }

                read() {
                    return this.#state === null ? Promise.reject(new TypeError("The reader has let go of the stream")) : this.#state.read();
                }

                cancel(reason) {
                    return this.#state === null ? Promise.reject(new TypeError("The reader has let go of the stream")) : this.#state.cancel(reason);
                }

                releaseLock() {
                    if (this.#state === null) {
                        return;
                    }
                    const released = new TypeError("The reader has let go of the stream");
                    this.#state.waiting.splice(0).forEach((read) => read.reject(released));
                    this.#closed = Promise.reject(released);
                    this.#closed.catch(() => undefined);
                    this.#state.reader = null;
                    this.#state = null;
                }
            }

            const single = (bytes) => new ReadableStream({
                start(controller) {
                    if (bytes.byteLength > 0) {
                        controller.enqueue(bytes);
                    }
                    controller.close();
                }
            });
            const whole = async (stream) => {
                const parts = [];
                for await (const part of stream) {
                    const bytes = BYTES(part);
                    if (bytes === null) {
                        throw new TypeError("A body is made of bytes");
                    }
                    parts.push(bytes);
                }
                return joined(parts);
            };

            let bytesOf;
            class Blob {
                #bytes;
                #type;

                static {
                    bytesOf = (blob) => blob.#bytes;
                }

                constructor(parts = [], options = {}) {
                    if (parts === null || typeof parts !== "object" || typeof parts[Symbol.iterator] !== "function") {
                        throw new TypeError("A blob is made of a list of parts");
                    }
                    this.#bytes = joined(Array.from(parts, (part) => part instanceof Blob ? part.#bytes : BYTES(part) ?? utf8(part)));
                    const type = String(options?.type ?? "");
                    this.#type = /[^\\x20-\\x7e]/.test(type) ? "" : type.toLowerCase();
                }

                get size() {
                    return this.#bytes.byteLength;
                }

                get type() {
                    return this.#type;
                }

                slice(start = 0, end = this.size, type = "") {
                    const part = new Blob([], { type });
                    part.#bytes = this.#bytes.slice(start, end);
                    return part;
                }

                async text() {
                    return decode(this.#bytes);
                }

                async arrayBuffer() {
                    return this.#bytes.slice().buffer;
                }

                async bytes() {
                    return this.#bytes.slice();
                }

                stream() {
                    return single(this.#bytes.slice());
                }

                get [Symbol.toStringTag]() {
                    return "Blob";
                }
            }

            class File extends Blob {
                #name;
                #lastModified;

                constructor(parts, name, options = {}) {
                    if (arguments.length < 2) {
                        throw new TypeError("A file has parts and a name");
                    }
                    super(parts, options);
                    this.#name = String(name).toWellFormed();
                    this.#lastModified = Number(options?.lastModified ?? Date.now());
                }

                get name() {
                    return this.#name;
                }

                get lastModified() {
                    return this.#lastModified;
                }

                get webkitRelativePath() {
                    return "";
                }

                get [Symbol.toStringTag]() {
                    return "File";
                }
            }

            const entry = (name, value, filename) => {
                if (filename !== undefined && !(value instanceof Blob)) {
                    throw new TypeError("Only a file has a name of its own in a form");
                }
                const held = !(value instanceof Blob) ? String(value).toWellFormed()
                    : value instanceof File && filename === undefined ? value
                    : new File([value], filename ?? "blob", { type: value.type, ...(value instanceof File ? { lastModified: value.lastModified } : {}) });
                return [String(name).toWellFormed(), held];
            };
            class FormData {
                #list = [];

                constructor(form) {
                    if (form !== undefined) {
                        throw new TypeError("There are no forms to read here");
                    }
                }

                append(name, value, filename) {
                    this.#list.push(entry(name, value, filename));
                }

                set(name, value, filename) {
                    const added = entry(name, value, filename);
                    const first = this.#list.findIndex(([key]) => key === added[0]);
                    if (first < 0) {
                        this.#list.push(added);
                    } else {
                        this.#list[first] = added;
                        this.#list = this.#list.filter(([key], i) => i <= first || key !== added[0]);
                    }
                }

                delete(name) {
                    this.#list = this.#list.filter(([key]) => key !== String(name));
                }

                get(name) {
                    return this.#list.find(([key]) => key === String(name))?.[1] ?? null;
                }

                getAll(name) {
                    return this.#list.filter(([key]) => key === String(name)).map(([, value]) => value);
                }

                has(name) {
                    return this.#list.some(([key]) => key === String(name));
                }

                forEach(callback, thisArg) {
                    for (const [name, value] of this) {
                        callback.call(thisArg, value, name, this);
                    }
                }

                *entries() {
                    for (let i = 0; i < this.#list.length; i++) {
                        yield [...this.#list[i]];
                    }
                }

                *keys() {
                    for (const [name] of this.entries()) {
                        yield name;
                    }
                }

                *values() {
                    for (const [, value] of this.entries()) {
                        yield value;
                    }
                }

                [Symbol.iterator]() {
                    return this.entries();
                }

                get [Symbol.toStringTag]() {
                    return "FormData";
                }
            }

            const multipart = (form) => {
                const boundary = "----micronaut" + crypto.randomUUID().replaceAll("-", "");
                const escaped = (name) => name.replace(/\\r\\n|\\r|\\n/g, "%0D%0A").replaceAll('"', "%22");
                const parts = [];
                for (const [name, value] of form) {
                    const file = value instanceof File;
                    parts.push(utf8(`--${boundary}\\r\\nContent-Disposition: form-data; name="${escaped(name)}"`
                        + (file ? `; filename="${escaped(value.name)}"\\r\\nContent-Type: ${value.type || "application/octet-stream"}` : "") + "\\r\\n\\r\\n"));
                    parts.push(file ? bytesOf(value) : utf8(value.replace(/\\r\\n|\\r|\\n/g, "\\r\\n")));
                    parts.push(utf8("\\r\\n"));
                }
                parts.push(utf8(`--${boundary}--\\r\\n`));
                return { bytes: joined(parts), type: "multipart/form-data; boundary=" + boundary };
            };

            // What a body is made of: bytes or a stream of them, and the content type it has where none is given
            const extracted = (body) => {
                if (body === null || body === undefined) {
                    return null;
                }
                if (body instanceof ReadableStream) {
                    if (body.locked || state(body).disturbed) {
                        throw new TypeError("The stream has been read or is being read");
                    }
                    return { stream: body };
                }
                if (body instanceof Blob) {
                    return { bytes: bytesOf(body), type: body.type || undefined };
                }
                if (body instanceof URLSearchParams) {
                    return { bytes: utf8(body), type: "application/x-www-form-urlencoded;charset=UTF-8" };
                }
                if (body instanceof FormData) {
                    return multipart(body);
                }
                const bytes = BYTES(body);
                return bytes !== null ? { bytes } : { bytes: utf8(body), type: "text/plain;charset=UTF-8" };
            };

            let bodyOf;
            class Body {
                #body = null;

                static {
                    bodyOf = (owner) => owner.#body;
                }

                constructor(body) {
                    this.#body = body;
                }

                get body() {
                    if (this.#body === null) {
                        return null;
                    }
                    this.#body.stream ??= single(this.#body.bytes);
                    return this.#body.stream;
                }

                get bodyUsed() {
                    return this.#body !== null && this.#body.stream !== undefined ? state(this.#body.stream).disturbed : this.#body?.used === true;
                }

                async bytes() {
                    if (this.#body === null) {
                        return new Uint8Array(0);
                    }
                    if (this.bodyUsed || this.#body.stream?.locked) {
                        throw new TypeError("The body has been read or is being read");
                    }
                    if (this.#body.stream !== undefined) {
                        return whole(this.#body.stream);
                    }
                    this.#body.used = true;
                    return this.#body.bytes.slice();
                }

                async arrayBuffer() {
                    return (await this.bytes()).buffer;
                }

                async text() {
                    return text(await this.bytes());
                }

                async json() {
                    return JSON.parse(await this.text());
                }

                async blob() {
                    return new Blob([await this.bytes()], { type: this.headers.get("content-type") ?? "" });
                }

                async formData() {
                    const type = this.headers.get("content-type") ?? "";
                    if (!/^application\\/x-www-form-urlencoded\\s*(;|$)/i.test(type)) {
                        throw new TypeError("A form is read from application/x-www-form-urlencoded, not from " + (type || "a body without a type"));
                    }
                    const form = new FormData();
                    new URLSearchParams(await this.text()).forEach((value, name) => form.append(name, value));
                    return form;
                }
            }

            const copied = (owner) => {
                const body = bodyOf(owner);
                if (owner.bodyUsed || body?.stream?.locked) {
                    throw new TypeError("The body has been read or is being read");
                }
                if (body === null) {
                    return null;
                }
                if (body.stream === undefined) {
                    return { bytes: body.bytes };
                }
                const [one, other] = body.stream.tee();
                body.stream = one;
                return { stream: other };
            };

            // A request made of another takes its body, which is then used
            const taken = (owner) => {
                const body = bodyOf(owner);
                if (owner.bodyUsed || body?.stream?.locked) {
                    throw new TypeError("The body has been read or is being read");
                }
                if (body === null) {
                    return null;
                }
                if (body.stream === undefined) {
                    body.used = true;
                    return { bytes: body.bytes };
                }
                const stream = ReadableStream.from(body.stream);
                state(body.stream).disturbed = true;
                return { stream };
            };

            const METHODS = ["DELETE", "GET", "HEAD", "OPTIONS", "POST", "PUT"];
            const CLONED = Symbol("cloned");
            const TOKEN = /^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$/;
            class Request extends Body {
                #url;
                #method;
                #headers;
                #signal;

                constructor(input, init = {}) {
                    const from = input instanceof Request ? input : null;
                    const url = from !== null ? from.url : new URL(String(input)).href;
                    if (from === null && /^[a-z]+:\\/\\/[^/]*@/i.test(url)) {
                        throw new TypeError("The URL of a request has no name and password in it");
                    }
                    let method = init.method === undefined ? from?.method ?? "GET" : String(init.method);
                    if (!TOKEN.test(method) || /^(connect|trace|track)$/i.test(method)) {
                        throw new TypeError("Not the method of a request: " + method);
                    }
                    method = METHODS.includes(method.toUpperCase()) ? method.toUpperCase() : method;
                    const headers = new Headers(init.headers ?? from?.headers);
                    const given = init.body !== undefined && init.body !== null;
                    if ((given || from !== null && init.body === undefined && bodyOf(from) !== null) && (method === "GET" || method === "HEAD")) {
                        throw new TypeError("A request with the method " + method + " has no body");
                    }
                    const body = given ? extracted(init.body) : from !== null && init.body === undefined ? init[CLONED] ? copied(from) : taken(from) : null;
                    if (init.redirect !== undefined && init.redirect !== "follow") {
                        throw new TypeError("What a request does where it is redirected is configured for the HTTP client: " + init.redirect);
                    }
                    super(body);
                    if (body?.type !== undefined && !headers.has("content-type")) {
                        headers.set("content-type", body.type);
                    }
                    this.#url = url;
                    this.#method = method;
                    this.#headers = headers;
                    this.#signal = (init.signal === undefined ? from?.signal : init.signal) ?? new AbortController().signal;
                }

                get url() {
                    return this.#url;
                }

                get method() {
                    return this.#method;
                }

                get headers() {
                    return this.#headers;
                }

                get signal() {
                    return this.#signal;
                }

                get redirect() {
                    return "follow";
                }

                clone() {
                    return new Request(this, { [CLONED]: true });
                }

                get [Symbol.toStringTag]() {
                    return "Request";
                }
            }

            const REASON = /^[\\t\\x20-\\x7e\\x80-\\xff]*$/;
            let received;
            class Response extends Body {
                #status;
                #statusText;
                #headers;
                #url = "";
                #type = "default";

                static {
                    received = (status, statusText, headers, url, body) => {
                        const held = new Response(body === null ? null : body, { statusText, headers });
                        held.#status = status;
                        held.#url = url;
                        held.#type = "basic";
                        return held;
                    };
                }

                constructor(body = null, init = {}) {
                    const status = init?.status === undefined ? 200 : Number(init.status);
                    if (!Number.isInteger(status) || status < 200 || status > 599) {
                        throw new RangeError("Not the status of a response: " + init.status);
                    }
                    const statusText = String(init?.statusText ?? "");
                    if (!REASON.test(statusText)) {
                        throw new TypeError("Not the text of a status: " + statusText);
                    }
                    const held = extracted(body);
                    if (held !== null && [204, 205, 304].includes(status)) {
                        throw new TypeError("A response with the status " + status + " has no body");
                    }
                    super(held);
                    this.#status = status;
                    this.#statusText = statusText;
                    this.#headers = new Headers(init?.headers);
                    if (held?.type !== undefined && !this.#headers.has("content-type")) {
                        this.#headers.set("content-type", held.type);
                    }
                }

                static json(data, init = {}) {
                    const written = JSON.stringify(data);
                    if (written === undefined) {
                        throw new TypeError("Nothing of it can be written as JSON");
                    }
                    const headers = new Headers(init.headers);
                    if (!headers.has("content-type")) {
                        headers.set("content-type", "application/json");
                    }
                    return new Response(utf8(written), { ...init, headers });
                }

                static error() {
                    const response = new Response();
                    response.#status = 0;
                    response.#type = "error";
                    return response;
                }

                static redirect(url, status = 302) {
                    const location = new URL(String(url)).href;
                    if (![301, 302, 303, 307, 308].includes(status)) {
                        throw new RangeError("Not the status of a redirect: " + status);
                    }
                    return new Response(null, { status, headers: { location } });
                }

                get status() {
                    return this.#status;
                }

                get ok() {
                    return this.#status >= 200 && this.#status < 300;
                }

                get statusText() {
                    return this.#statusText;
                }

                get headers() {
                    return this.#headers;
                }

                get url() {
                    return this.#url;
                }

                get type() {
                    return this.#type;
                }

                get redirected() {
                    return false;
                }

                clone() {
                    const body = copied(this);
                    const cloned = new Response(body === null ? null : body.stream ?? body.bytes, { statusText: this.#statusText, headers: this.#headers });
                    cloned.#status = this.#status;
                    cloned.#url = this.#url;
                    cloned.#type = this.#type;
                    return cloned;
                }

                get [Symbol.toStringTag]() {
                    return "Response";
                }
            }

            // A signal may outlive the requests it was given to, as one that ends what an application waits for when it
            // stops. Once a response has arrived the signal holds its body weakly, and finds here what aborts it: a
            // response that nothing holds is then not held by the signal of its request.
            const bodyAborts = new WeakMap();
            const abortsBody = (weak) => () => {
                const stream = weak.deref();
                if (stream !== undefined) {
                    bodyAborts.get(stream)?.();
                }
            };
            // A body that is neither read nor cancelled keeps its connection. When nothing holds its stream any more,
            // the client is told that the response is not read, and the signal is listened to no longer.
            const abandoned = new FinalizationRegistry((held) => {
                held.signal.removeEventListener("abort", held.aborted);
                held.unread?.();
            });

            const fetch = async (input, init) => {
                const request = new Request(input, init);
                const signal = request.signal;
                signal.throwIfAborted();
                if (!/^https?:/.test(request.url)) {
                    throw new TypeError("Only http and https are fetched: " + request.url);
                }
                const held = bodyOf(request);
                const body = held === null ? null : held.bytes ?? await whole(request.body);
                signal.throwIfAborted();
                return new Promise((resolve, reject) => {
                    let control;
                    let controller = null;
                    let pulled = null;
                    let over = false;
                    let stream = null;
                    const ended = () => {
                        over = true;
                        signal.removeEventListener("abort", aborted);
                        if (stream !== null) {
                            abandoned.unregister(stream);
                        }
                        pulled?.resolve(undefined);
                        pulled = null;
                    };
                    const failed = (reason) => {
                        if (over) {
                            return;
                        }
                        ended();
                        if (controller !== null) {
                            controller.error(reason);
                        } else {
                            reject(reason);
                        }
                    };
                    const abort = () => {
                        failed(signal.reason);
                        control?.cancel();
                    };
                    // while the request is sent the signal holds it, and after that its body, weakly
                    let aborted = abort;
                    signal.addEventListener("abort", aborted);
                    control = send(request.method, request.url, [...request.headers].flat(), body, {
                        head(status, reason, names, hasBody) {
                            if (over) {
                                return;
                            }
                            const headers = new Headers();
                            for (let i = 0; i < names.length; i += 2) {
                                headers.append(names[i], names[i + 1]);
                            }
                            stream = !hasBody ? null : new ReadableStream({
                                start(given) {
                                    controller = given;
                                },
                                pull() {
                                    pulled = Promise.withResolvers();
                                    control.pull();
                                    return pulled.promise;
                                },
                                cancel() {
                                    ended();
                                    control.cancel();
                                }
                            }, { highWaterMark: 0 });
                            if (stream === null) {
                                ended();
                            } else {
                                signal.removeEventListener("abort", aborted);
                                bodyAborts.set(stream, abort);
                                aborted = abortsBody(new WeakRef(stream));
                                signal.addEventListener("abort", aborted);
                                abandoned.register(stream, { signal, aborted, unread: control?.unread }, stream);
                            }
                            resolve(received(status, reason, headers, request.url.replace(/#.*$/, ""), stream));
                        },
                        chunk(bytes) {
                            if (over) {
                                return;
                            }
                            controller.enqueue(Uint8Array.from(bytes));
                            pulled?.resolve(undefined);
                            pulled = null;
                        },
                        end() {
                            if (!over) {
                                controller?.close();
                                ended();
                            }
                        },
                        error(message, cause) {
                            failed(new TypeError("fetch failed: " + message, { cause }));
                        }
                    });
                });
            };

            define("ReadableStream", ReadableStream);
            define("ReadableStreamDefaultReader", ReadableStreamDefaultReader);
            define("ReadableStreamDefaultController", ReadableStreamDefaultController);
            define("Blob", Blob);
            define("File", File);
            define("FormData", FormData);
            define("Request", Request);
            define("Response", Response);
            // What Java takes a response apart with where a route answers with one, see JsResponses: the status, its
            // text, the headers, and the body, whole where the response holds it whole and as its stream otherwise
            Object.defineProperty(globalThis, "__micronautAnswer", {
                value: (response) => {
                    if (!(response instanceof Response)) {
                        return null;
                    }
                    const body = bodyOf(response);
                    if (response.bodyUsed || body?.stream?.locked) {
                        throw new TypeError("The body of the response has been read or is being read");
                    }
                    const streamed = body !== null && body.stream !== undefined;
                    return [response.status, response.statusText, [...response.headers].flat(), body === null || streamed ? null : body.bytes, streamed ? body.stream : null];
                }
            });
            if (typeof globalThis.fetch === "undefined") {
                // there where the application has an HTTP client, which is known once it has started
                Object.defineProperty(globalThis, "fetch", {
                    configurable: true,
                    get() {
                        return available() ? fetch : undefined;
                    },
                    set(value) {
                        Object.defineProperty(globalThis, "fetch", { value, writable: true, configurable: true });
                    }
                });
            }
        })
        """;

    private JsFetch() {
    }
}
