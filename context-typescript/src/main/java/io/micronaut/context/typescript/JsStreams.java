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
 * The streams of the Streams standard that are written to and that transform: {@code WritableStream},
 * {@code TransformStream}, the two queuing strategies, the streams that encode and decode text, and
 * {@code pipeTo} and {@code pipeThrough} of the {@code ReadableStream} that {@link JsFetch} defines. A stream that
 * is written to takes one chunk at a time and tells its writer when to hold back; a transform holds back what
 * writes to it until what reads from it asks for more.
 *
 * <p>Each is defined only where it is missing. Streams of bytes with a reader that fills a buffer of the caller
 * are not written.</p>
 */
@Internal
final class JsStreams {

    /**
     * A function that defines the streams on the global object.
     */
    static final String SOURCE = """
        (function () {
            const define = (name, value) => {
                if (typeof globalThis[name] === "undefined") {
                    Object.defineProperty(globalThis, name, { value, writable: true, configurable: true, enumerable: false });
                }
            };
            const mark = (init) => {
                if (init === null || typeof init !== "object" || init.highWaterMark === undefined) {
                    throw new TypeError("A queuing strategy is made with a highWaterMark");
                }
                return Number(init.highWaterMark);
            };
            const one = () => 1;
            const byteLength = (chunk) => chunk.byteLength;

            class CountQueuingStrategy {
                #most;

                constructor(init) {
                    this.#most = mark(init);
                }

                get highWaterMark() {
                    return this.#most;
                }

                get size() {
                    return one;
                }
            }

            class ByteLengthQueuingStrategy {
                #most;

                constructor(init) {
                    this.#most = mark(init);
                }

                get highWaterMark() {
                    return this.#most;
                }

                get size() {
                    return byteLength;
                }
            }

            const most = (strategy, initial) => {
                const given = strategy?.highWaterMark;
                if (given === undefined) {
                    return initial;
                }
                const number = Number(given);
                if (Number.isNaN(number) || number < 0) {
                    throw new RangeError("The highWaterMark of a stream is a number that is not negative");
                }
                return number;
            };

            // A stream that is written to: a queue of chunks its sink takes one at a time
            class Sink {
                status = "writable";
                reason = undefined;
                queue = [];
                queued = 0;
                started = false;
                busy = false;
                closing = null;
                writer = null;
                closed = Promise.withResolvers();
                ready = Promise.withResolvers();
                held = false;
                stop = new AbortController();

                constructor(sink, strategy) {
                    this.sink = sink;
                    this.most = most(strategy, 1);
                    this.size = typeof strategy?.size === "function" ? strategy.size : one;
                    this.closed.promise.catch(() => undefined);
                    this.ready.resolve(undefined);
                }

                desired() {
                    return this.status === "errored" ? null : this.status === "closed" ? 0 : this.most - this.queued;
                }

                // the writer is told to hold back while the queue is full, and to go on once it is not
                hold() {
                    const held = this.status === "writable" && this.closing === null && this.most - this.queued <= 0;
                    if (held && !this.held) {
                        this.ready = Promise.withResolvers();
                    } else if (!held && this.held) {
                        this.ready.resolve(undefined);
                    }
                    this.held = held;
                }

                write(chunk) {
                    if (this.status === "errored") {
                        return Promise.reject(this.reason);
                    }
                    if (this.status !== "writable" || this.closing !== null) {
                        return Promise.reject(new TypeError("A stream that is closed takes nothing more"));
                    }
                    let size;
                    try {
                        size = Number(this.size(chunk));
                        if (Number.isNaN(size) || size < 0 || size === Infinity) {
                            throw new RangeError("The size of a chunk is a finite number that is not negative");
                        }
                    } catch (e) {
                        this.fail(e);
                        return Promise.reject(e);
                    }
                    const done = Promise.withResolvers();
                    this.queue.push({ chunk, size, done });
                    this.queued += size;
                    this.hold();
                    this.advance();
                    return done.promise;
                }

                close() {
                    if (this.status === "errored") {
                        return Promise.reject(this.reason);
                    }
                    if (this.status !== "writable" || this.closing !== null) {
                        return Promise.reject(new TypeError("The stream is closed"));
                    }
                    this.closing = Promise.withResolvers();
                    this.hold();
                    this.advance();
                    return this.closing.promise;
                }

                advance() {
                    if (!this.started || this.busy || this.status !== "writable") {
                        return;
                    }
                    if (this.queue.length > 0) {
                        const entry = this.queue[0];
                        this.busy = true;
                        let written;
                        try {
                            written = Promise.resolve(this.sink.write?.(entry.chunk, this.controller));
                        } catch (e) {
                            written = Promise.reject(e);
                        }
                        written.then(() => {
                            this.busy = false;
                            this.written?.resolve(undefined);
                            if (this.status !== "writable") {
                                return;
                            }
                            this.queue.shift();
                            this.queued -= entry.size;
                            entry.done.resolve(undefined);
                            this.hold();
                            this.advance();
                        }, (e) => {
                            this.busy = false;
                            this.written?.resolve(undefined);
                            this.fail(e);
                        });
                    } else if (this.closing !== null) {
                        this.busy = true;
                        let ended;
                        try {
                            ended = Promise.resolve(this.sink.close?.());
                        } catch (e) {
                            ended = Promise.reject(e);
                        }
                        ended.then(() => {
                            this.busy = false;
                            this.status = "closed";
                            this.closing.resolve(undefined);
                            this.closed.resolve(undefined);
                        }, (e) => {
                            this.busy = false;
                            this.fail(e);
                        });
                    }
                }

                fail(reason) {
                    if (this.status !== "writable") {
                        return;
                    }
                    this.status = "errored";
                    this.reason = reason;
                    this.queue.splice(0).forEach((entry) => entry.done.reject(reason));
                    this.queued = 0;
                    if (this.closing !== null) {
                        this.closing.reject(reason);
                        this.closing.promise.catch(() => undefined);
                    }
                    this.closed.reject(reason);
                    if (!this.held) {
                        this.ready = Promise.withResolvers();
                    }
                    this.held = false;
                    this.ready.reject(reason);
                    this.ready.promise.catch(() => undefined);
                }

                abort(reason) {
                    if (this.status !== "writable") {
                        return Promise.resolve(undefined);
                    }
                    this.stop.abort(reason);
                    // a chunk the sink is writing is written before the sink is told
                    const written = this.busy ? (this.written = Promise.withResolvers()).promise : Promise.resolve(undefined);
                    this.fail(reason);
                    return written.then(() => this.sink.abort?.(reason)).then(() => undefined);
                }
            }

            let sinkOf;
            const sinks = new WeakMap();
            class WritableStreamDefaultController {
                constructor(state) {
                    sinks.set(this, state);
                }

                get signal() {
                    return sinks.get(this).stop.signal;
                }

                error(reason) {
                    sinks.get(this).fail(reason);
                }
            }

            class WritableStream {
                #state;

                static {
                    sinkOf = (stream) => stream.#state;
                }

                constructor(sink = {}, strategy = {}) {
                    if (sink === null || typeof sink !== "object") {
                        throw new TypeError("A stream writes to an object");
                    }
                    if (sink.type !== undefined) {
                        throw new RangeError("A stream of the type " + sink.type + " is not supported");
                    }
                    const state = new Sink(sink, strategy);
                    this.#state = state;
                    state.controller = new WritableStreamDefaultController(state);
                    const started = sink.start?.(state.controller);
                    Promise.resolve(started).then(() => {
                        state.started = true;
                        state.advance();
                    }, (e) => state.fail(e));
                }

                get locked() {
                    return this.#state.writer !== null;
                }

                abort(reason) {
                    return this.locked ? Promise.reject(new TypeError("A stream that has a writer is aborted by it")) : this.#state.abort(reason);
                }

                close() {
                    return this.locked ? Promise.reject(new TypeError("A stream that has a writer is closed by it")) : this.#state.close();
                }

                getWriter() {
                    return new WritableStreamDefaultWriter(this);
                }

                get [Symbol.toStringTag]() {
                    return "WritableStream";
                }
            }

            class WritableStreamDefaultWriter {
                #state;
                #released = null;

                constructor(stream) {
                    const state = sinkOf(stream);
                    if (state.writer !== null) {
                        throw new TypeError("The stream has a writer");
                    }
                    state.writer = this;
                    this.#state = state;
                }

                get closed() {
                    return this.#released ?? this.#state.closed.promise;
                }

                get ready() {
                    return this.#released ?? this.#state.ready.promise;
                }

                get desiredSize() {
                    if (this.#released !== null) {
                        throw new TypeError("The writer has let go of the stream");
                    }
                    return this.#state.desired();
                }

                write(chunk) {
                    return this.#released ?? this.#state.write(chunk);
                }

                close() {
                    return this.#released ?? this.#state.close();
                }

                abort(reason) {
                    return this.#released ?? this.#state.abort(reason);
                }

                releaseLock() {
                    if (this.#released !== null) {
                        return;
                    }
                    this.#released = Promise.reject(new TypeError("The writer has let go of the stream"));
                    this.#released.catch(() => undefined);
                    this.#state.writer = null;
                }
            }

            // A pair of streams: what is written to the one is read from the other, as its transformer makes it
            const transforms = new WeakMap();
            class TransformStreamDefaultController {
                constructor(pair) {
                    transforms.set(this, pair);
                }

                get desiredSize() {
                    return transforms.get(this).source.desiredSize;
                }

                enqueue(chunk) {
                    const pair = transforms.get(this);
                    // the reading side asks for more as it takes the chunk, if it wants more
                    pair.held = true;
                    pair.source.enqueue(chunk);
                }

                error(reason) {
                    transforms.get(this).fail(reason);
                }

                terminate() {
                    const pair = transforms.get(this);
                    if (!pair.over) {
                        pair.over = true;
                        pair.source.close();
                    }
                    const reason = new TypeError("The transform has ended");
                    pair.failed ??= { reason };
                    pair.sink.error(reason);
                    pair.release();
                }
            }

            class TransformStream {
                #readable;
                #writable;

                constructor(transformer = {}, writableStrategy = {}, readableStrategy = {}) {
                    if (transformer === null || typeof transformer !== "object") {
                        throw new TypeError("A stream is transformed by an object");
                    }
                    if (transformer.readableType !== undefined || transformer.writableType !== undefined) {
                        throw new RangeError("A transform of a type is not supported");
                    }
                    const pair = {
                        held: true,
                        waiting: null,
                        failed: null,
                        over: false,
                        release() {
                            this.waiting?.resolve(undefined);
                            this.waiting = null;
                        },
                        fail(reason) {
                            if (this.failed === null) {
                                this.failed = { reason };
                            }
                            if (!this.over) {
                                this.over = true;
                                this.source.error(reason);
                            }
                            this.sink.error(reason);
                            this.release();
                        }
                    };
                    const controller = new TransformStreamDefaultController(pair);
                    this.#readable = new ReadableStream({
                        start(source) {
                            pair.source = source;
                        },
                        pull() {
                            pair.held = false;
                            pair.release();
                        },
                        cancel(reason) {
                            pair.over = true;
                            pair.failed = { reason };
                            pair.sink.error(reason);
                            pair.release();
                            return transformer.cancel?.(reason);
                        }
                    }, { highWaterMark: most(readableStrategy, 0) });
                    this.#writable = new WritableStream({
                        start(sink) {
                            pair.sink = sink;
                            // a write that waits for the reading side is let go of where the stream is aborted
                            sink.signal.addEventListener("abort", () => {
                                pair.failed ??= { reason: sink.signal.reason };
                                pair.release();
                            }, { once: true });
                            return transformer.start?.(controller);
                        },
                        async write(chunk) {
                            while (pair.held && pair.failed === null) {
                                pair.waiting = Promise.withResolvers();
                                await pair.waiting.promise;
                            }
                            if (pair.failed !== null) {
                                throw pair.failed.reason;
                            }
                            try {
                                if (typeof transformer.transform === "function") {
                                    await transformer.transform(chunk, controller);
                                } else {
                                    controller.enqueue(chunk);
                                }
                            } catch (e) {
                                pair.fail(e);
                                throw e;
                            }
                        },
                        async close() {
                            try {
                                await transformer.flush?.(controller);
                            } catch (e) {
                                pair.fail(e);
                                throw e;
                            }
                            if (!pair.over) {
                                pair.over = true;
                                pair.source.close();
                            }
                        },
                        abort(reason) {
                            if (!pair.over) {
                                pair.over = true;
                                pair.source.error(reason);
                            }
                            return transformer.cancel?.(reason);
                        }
                    }, { highWaterMark: most(writableStrategy, 1), size: writableStrategy?.size });
                }

                get readable() {
                    return this.#readable;
                }

                get writable() {
                    return this.#writable;
                }

                get [Symbol.toStringTag]() {
                    return "TransformStream";
                }
            }

            // Text to its bytes in UTF-8: half of a pair of surrogates at the end of a chunk waits for the next chunk
            class TextEncoderStream {
                #transform;

                constructor() {
                    const encoder = new TextEncoder();
                    let pending = "";
                    this.#transform = new TransformStream({
                        transform(chunk, controller) {
                            let text = pending + String(chunk);
                            pending = "";
                            const last = text.charCodeAt(text.length - 1);
                            if (last >= 0xd800 && last <= 0xdbff) {
                                pending = text.slice(-1);
                                text = text.slice(0, -1);
                            }
                            if (text.length > 0) {
                                controller.enqueue(encoder.encode(text));
                            }
                        },
                        flush(controller) {
                            if (pending.length > 0) {
                                // the replacement character, for half a pair that nothing followed
                                controller.enqueue(Uint8Array.of(0xef, 0xbf, 0xbd));
                            }
                        }
                    });
                }

                get encoding() {
                    return "utf-8";
                }

                get readable() {
                    return this.#transform.readable;
                }

                get writable() {
                    return this.#transform.writable;
                }

                get [Symbol.toStringTag]() {
                    return "TextEncoderStream";
                }
            }

            class TextDecoderStream {
                #transform;
                #decoder;

                constructor(label = "utf-8", options = {}) {
                    const decoder = new TextDecoder(label, options);
                    this.#decoder = decoder;
                    this.#transform = new TransformStream({
                        transform(chunk, controller) {
                            if (!(chunk instanceof ArrayBuffer) && !ArrayBuffer.isView(chunk)) {
                                throw new TypeError("A stream that decodes text is written bytes");
                            }
                            const text = decoder.decode(chunk, { stream: true });
                            if (text.length > 0) {
                                controller.enqueue(text);
                            }
                        },
                        flush(controller) {
                            const text = decoder.decode();
                            if (text.length > 0) {
                                controller.enqueue(text);
                            }
                        }
                    });
                }

                get encoding() {
                    return this.#decoder.encoding;
                }

                get fatal() {
                    return this.#decoder.fatal;
                }

                get ignoreBOM() {
                    return this.#decoder.ignoreBOM;
                }

                get readable() {
                    return this.#transform.readable;
                }

                get writable() {
                    return this.#transform.writable;
                }

                get [Symbol.toStringTag]() {
                    return "TextDecoderStream";
                }
            }

            // Reads a stream into another until one of them ends, fails, or a signal says to stop
            const pipe = async (reader, writer, options) => {
                const { preventClose = false, preventAbort = false, preventCancel = false, signal } = options ?? {};
                const tagged = (side) => (reason) => {
                    throw { piped: side, reason };
                };
                const destination = writer.closed.then(() => tagged("destination")(new TypeError("The stream that is piped to is closed")), tagged("destination"));
                destination.catch(() => undefined);
                const racers = [destination];
                if (signal !== undefined) {
                    const stopped = new Promise((ignored, reject) => {
                        const stop = () => reject({ piped: "signal", reason: signal.reason });
                        if (signal.aborted) {
                            stop();
                        } else {
                            signal.addEventListener("abort", stop, { once: true });
                        }
                    });
                    stopped.catch(() => undefined);
                    racers.push(stopped);
                }
                const first = (promise) => Promise.race([promise, ...racers]);
                let last = Promise.resolve(undefined);
                let failure = null;
                try {
                    while (true) {
                        await first(writer.ready.catch(tagged("destination")));
                        const read = await first(reader.read().catch(tagged("source")));
                        if (read.done) {
                            break;
                        }
                        last = writer.write(read.value);
                        last.catch(() => undefined);
                    }
                } catch (e) {
                    failure = e !== null && typeof e === "object" && "piped" in e ? e : { piped: "destination", reason: e };
                }
                try {
                    if (failure === null) {
                        // the source has ended: what was written is awaited, and the destination closed
                        await (preventClose ? last : writer.close());
                        return;
                    }
                    const actions = [];
                    if (failure.piped !== "destination") {
                        actions.push(preventAbort ? last.catch(() => undefined) : writer.abort(failure.reason));
                    }
                    if (failure.piped !== "source" && !preventCancel) {
                        actions.push(reader.cancel(failure.reason));
                    }
                    await Promise.allSettled(actions);
                    throw failure.reason;
                } finally {
                    reader.releaseLock();
                    writer.releaseLock();
                }
            };

            define("CountQueuingStrategy", CountQueuingStrategy);
            define("ByteLengthQueuingStrategy", ByteLengthQueuingStrategy);
            define("WritableStream", WritableStream);
            define("WritableStreamDefaultWriter", WritableStreamDefaultWriter);
            define("WritableStreamDefaultController", WritableStreamDefaultController);
            define("TransformStream", TransformStream);
            define("TransformStreamDefaultController", TransformStreamDefaultController);
            define("TextEncoderStream", TextEncoderStream);
            define("TextDecoderStream", TextDecoderStream);

            const readable = globalThis.ReadableStream?.prototype;
            if (readable !== undefined && typeof readable.pipeTo !== "function") {
                const method = (value) => ({ value, writable: true, configurable: true, enumerable: false });
                Object.defineProperties(readable, {
                    pipeTo: method(function pipeTo(destination, options = undefined) {
                        if (this.locked || destination?.locked) {
                            return Promise.reject(new TypeError("A stream that has a reader or a writer cannot be piped"));
                        }
                        let reader;
                        let writer;
                        try {
                            writer = destination.getWriter();
                            reader = this.getReader();
                        } catch (e) {
                            writer?.releaseLock();
                            return Promise.reject(e);
                        }
                        return pipe(reader, writer, options);
                    }),
                    pipeThrough: method(function pipeThrough(transform, options = undefined) {
                        if (this.locked || transform?.writable?.locked) {
                            throw new TypeError("A stream that has a reader or a writer cannot be piped");
                        }
                        const writer = transform.writable.getWriter();
                        pipe(this.getReader(), writer, options).catch(() => undefined);
                        return transform.readable;
                    })
                });
            }
        })
        """;

    private JsStreams() {
    }
}
