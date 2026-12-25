const collect = async (stream) => {
    const chunks = [];
    for await (const chunk of stream) {
        chunks.push(chunk);
    }
    return chunks;
};
const settled = (promise) => promise.then(() => "resolved", (e) => "rejected " + (e?.message ?? e));
const pending = (promise) => Promise.race([promise.then(() => "settled", () => "settled"), new Promise((resolve) => setTimeout(() => resolve("pending"), 20))]);
const source = (...chunks) => new ReadableStream({
    start(controller) {
        chunks.forEach((chunk) => controller.enqueue(chunk));
        controller.close();
    }
});

// chunks a pipe has passed on and sources it has read to their end, and what lets its destination go on
let passed = [];
let goOn;
let ended;

export class Streams {
    async writable() {
        const seen = [];
        let release;
        const stream = new WritableStream({
            start() {
                seen.push("start");
            },
            async write(chunk) {
                seen.push("write " + chunk);
                if (chunk === "slow") {
                    await new Promise((resolve) => {
                        release = resolve;
                    });
                }
            },
            close() {
                seen.push("close");
            }
        }, new CountQueuingStrategy({ highWaterMark: 2 }));
        const writer = stream.getWriter();
        const sizes = [writer.desiredSize];
        const first = writer.write("a");
        sizes.push(writer.desiredSize);
        const second = writer.write("slow");
        sizes.push(writer.desiredSize);
        const held = await pending(writer.ready);
        await first;
        sizes.push(writer.desiredSize);
        const third = writer.write("c");
        const stillHeld = await pending(writer.ready);
        release();
        await second;
        await third;
        const ready = await pending(writer.ready);
        const locked = [stream.locked];
        let twice;
        try {
            stream.getWriter();
        } catch (e) {
            twice = e.name;
        }
        await writer.close();
        await writer.closed;
        const after = await settled(writer.write("late"));
        writer.releaseLock();
        locked.push(stream.locked);
        return JSON.stringify({ seen, sizes, held, stillHeld, ready, locked, twice, after, tag: String(stream) });
    }

    async failures() {
        const failing = new WritableStream({
            write(chunk) {
                if (chunk === "bad") {
                    throw new Error("sink refused");
                }
            }
        });
        const writer = failing.getWriter();
        await writer.write("good");
        const refused = await settled(writer.write("bad"));
        const then = await settled(writer.write("more"));
        const closed = await settled(writer.closed);
        const ready = await settled(writer.ready);

        const reasons = [];
        const aborted = new WritableStream({
            start(controller) {
                controller.signal.addEventListener("abort", () => reasons.push("signal " + controller.signal.reason));
            },
            abort(reason) {
                reasons.push("abort " + reason);
            }
        });
        const other = aborted.getWriter();
        await other.abort("stop");
        const afterAbort = await settled(other.write("x"));

        let errored;
        const controlled = new WritableStream({
            start(controller) {
                errored = controller;
            }
        });
        errored.error(new Error("told"));
        const told = await settled(controlled.getWriter().write("x"));
        const typed = (() => {
            try {
                return new WritableStream({ type: "bytes" });
            } catch (e) {
                return e.name;
            }
        })();
        return JSON.stringify({ refused, then, closed, ready, reasons, afterAbort, told, typed });
    }

    async transforms() {
        const upper = () => new TransformStream({
            start(controller) {
                controller.enqueue("<");
            },
            transform(chunk, controller) {
                controller.enqueue(chunk.toUpperCase());
                if (chunk === "b") {
                    controller.enqueue("!");
                }
            },
            flush(controller) {
                controller.enqueue(">");
            }
        });
        const piped = await collect(source("a", "b", "c").pipeThrough(upper()));
        const identity = await collect(source(1, 2).pipeThrough(new TransformStream()));
        const chained = await collect(source("x").pipeThrough(upper()).pipeThrough(new TransformStream({
            transform(chunk, controller) {
                controller.enqueue(chunk + chunk);
            }
        })));

        // what writes is held back until what reads asks
        const pair = new TransformStream();
        const writer = pair.writable.getWriter();
        const write = writer.write("held");
        const before = await pending(write);
        const reader = pair.readable.getReader();
        const read = await reader.read();
        const after = await pending(write);

        const broken = new TransformStream({
            transform() {
                throw new Error("cannot transform");
            }
        });
        const brokenWriter = broken.writable.getWriter();
        const brokenRead = settled(broken.readable.getReader().read());
        const brokenWrite = await settled(brokenWriter.write("x"));

        const ended = new TransformStream({
            transform(chunk, controller) {
                controller.enqueue(chunk);
                controller.terminate();
            }
        });
        const endedWriter = ended.writable.getWriter();
        endedWriter.write("only").catch(() => undefined);
        const terminated = await collect(ended.readable);
        const afterEnd = await settled(endedWriter.write("more"));

        // an abort lets go of a write that waits for the reading side, and fails that side
        const stuck = new TransformStream();
        const stuckWriter = stuck.writable.getWriter();
        const stuckWrite = settled(stuckWriter.write("never read"));
        const aborted = [await settled(stuckWriter.abort("stop")), await stuckWrite, await settled(stuck.readable.getReader().read())];
        return JSON.stringify({ piped, identity, chained, before, read, after, brokenWrite, brokenRead: await brokenRead, terminated, afterEnd, aborted, tag: String(pair) });
    }

    async text() {
        const encoded = await collect(source("gr", "üße ", "\ud83d", "\ude00", "!").pipeThrough(new TextEncoderStream()));
        const bytes = encoded.map((chunk) => Array.from(chunk));
        const euro = [0xe2, 0x82, 0xac];
        const decoded = await collect(source(Uint8Array.of(0x61, euro[0]), Uint8Array.of(euro[1]), Uint8Array.of(euro[2], 0x62).buffer).pipeThrough(new TextDecoderStream()));
        const round = (await collect(source("héllo ", "wörld").pipeThrough(new TextEncoderStream()).pipeThrough(new TextDecoderStream()))).join("");
        const lone = (await collect(source("a\ud83d").pipeThrough(new TextEncoderStream()))).map((chunk) => Array.from(chunk));
        const wrong = await settled(collect(source("text").pipeThrough(new TextDecoderStream())));
        const encoder = new TextEncoderStream();
        const decoder = new TextDecoderStream("utf-8", { fatal: true });
        return JSON.stringify({ bytes, decoded, round, lone, wrong, properties: [encoder.encoding, decoder.encoding, decoder.fatal, decoder.ignoreBOM, String(encoder), String(decoder)] });
    }

    async pipes() {
        const sink = (seen, options = {}) => new WritableStream({
            write(chunk) {
                if (chunk === options.refuse) {
                    throw new Error("refused " + chunk);
                }
                seen.push(chunk);
            },
            close() {
                seen.push("closed");
            },
            abort(reason) {
                seen.push("aborted " + (reason?.message ?? reason));
            }
        });
        const whole = [];
        await source(1, 2, 3).pipeTo(sink(whole));

        const kept = [];
        const open = sink(kept);
        await source("a").pipeTo(open, { preventClose: true });
        await source("b").pipeTo(open);

        const failed = [];
        const failing = new ReadableStream({
            start(controller) {
                controller.enqueue("first");
            },
            pull(controller) {
                controller.error(new Error("source broke"));
            }
        }, { highWaterMark: 0 });
        const sourceFailure = await settled(failing.pipeTo(sink(failed)));

        const cancelled = [];
        const endless = new ReadableStream({
            pull(controller) {
                controller.enqueue("again");
            },
            cancel(reason) {
                cancelled.push("cancelled " + (reason?.message ?? reason));
            }
        }, { highWaterMark: 0 });
        const refused = [];
        const sinkFailure = await settled(endless.pipeTo(sink(refused, { refuse: "again" })));

        const stopped = [];
        const controller = new AbortController();
        let ticks = 0;
        const ticking = new ReadableStream({
            async pull(streamController) {
                await new Promise((resolve) => setTimeout(resolve, 2));
                streamController.enqueue(++ticks);
                if (ticks === 3) {
                    controller.abort(new Error("enough"));
                }
            },
            cancel(reason) {
                stopped.push("cancelled " + reason.message);
            }
        }, { highWaterMark: 0 });
        const signalled = await settled(ticking.pipeTo(sink(stopped), { signal: controller.signal }));

        const locked = source(1);
        locked.getReader();
        const lockedPipe = await settled(locked.pipeTo(sink([])));
        const piping = source(1);
        const through = new TransformStream();
        piping.pipeThrough(through);
        return JSON.stringify({ whole, kept, sourceFailure, failed, sinkFailure, cancelled, signalled, stopped, lockedPipe, lockedWhilePiped: [piping.locked, through.writable.locked] });
    }

    // what was read before the pipe ends is written, also where the destination takes several chunks at a time
    async pipesInHand() {
        const pipe = async (stop, options = {}) => {
            const seen = [];
            const controller = new AbortController();
            let count = 0;
            const from = new ReadableStream({
                pull(streamController) {
                    if (count === 4) {
                        if (stop === "fails") {
                            throw new Error("source broke");
                        }
                        // the signal says so while the destination has every chunk but the first in its queue
                        setTimeout(() => controller.abort(new Error("enough")), 1);
                        return new Promise(() => undefined);
                    }
                    streamController.enqueue(++count);
                },
                cancel(reason) {
                    seen.push("cancelled " + reason.message);
                }
            }, { highWaterMark: 0 });
            const to = new WritableStream({
                async write(chunk) {
                    await new Promise((resolve) => setTimeout(resolve, 5));
                    if (chunk === options.refuse) {
                        throw new Error("refused " + chunk);
                    }
                    seen.push(chunk);
                },
                abort(reason) {
                    seen.push("aborted " + reason.message);
                }
            }, { highWaterMark: 10 });
            seen.push(await settled(from.pipeTo(to, { signal: controller.signal, ...options })), from.locked, to.locked);
            return seen;
        };
        return JSON.stringify({
            fails: await pipe("fails"),
            failsAndKeeps: await pipe("fails", { preventAbort: true }),
            stopped: (await pipe("stops")).filter((seen) => typeof seen !== "string" || !seen.startsWith("cancelled")),
            stoppedAndKept: await pipe("stops", { preventAbort: true, preventCancel: true }),
            refused: await pipe("stops", { refuse: 2 })
        });
    }

    // pipes chunks to a destination that takes 100 of them and then waits
    async pipeMany(signalled) {
        passed = [];
        let count = 0;
        const from = new ReadableStream({
            pull(controller) {
                if (count === 150) {
                    controller.close();
                    return;
                }
                const chunk = { number: count++ };
                if (count <= 50) {
                    passed.push(new WeakRef(chunk));
                }
                controller.enqueue(chunk);
            }
        }, { highWaterMark: 0 });
        return new Promise((waits, fails) => {
            let written = 0;
            ended = from.pipeTo(new WritableStream({
                async write() {
                    if (++written === 100) {
                        await new Promise((resolve) => {
                            goOn = resolve;
                            waits("waits");
                        });
                    }
                }
            }), signalled ? { signal: new AbortController().signal } : {}).then(() => "piped " + written);
            ended.catch(fails);
        });
    }

    // pipes streams one after the other to a destination that stays open
    async pipeInTurn() {
        passed = [];
        const open = new WritableStream();
        for (let i = 0; i < 20; i++) {
            const from = source(i);
            passed.push(new WeakRef(from));
            await from.pipeTo(open, { preventClose: true });
        }
        goOn = () => open.close();
        ended = open;
        return "waits";
    }

    async held() {
        await new Promise((resolve) => setTimeout(resolve, 5));
        return String(passed.filter((reference) => reference.deref() !== undefined).length);
    }

    async finish() {
        goOn();
        return String(await ended);
    }

    strategies() {
        const count = new CountQueuingStrategy({ highWaterMark: 3 });
        const bytes = new ByteLengthQueuingStrategy({ highWaterMark: 1024 });
        let missing;
        try {
            new CountQueuingStrategy({});
        } catch (e) {
            missing = e.name;
        }
        return JSON.stringify({ count: [count.highWaterMark, count.size("anything")], bytes: [bytes.highWaterMark, bytes.size(new Uint8Array(7))], missing });
    }

    async sized() {
        // a queue that is measured in bytes holds its writer back once the bytes written reach the mark
        const stream = new WritableStream({
            write() {
                return new Promise(() => undefined);
            }
        }, new ByteLengthQueuingStrategy({ highWaterMark: 10 }));
        const writer = stream.getWriter();
        const sizes = [writer.desiredSize];
        writer.write(new Uint8Array(4)).catch(() => undefined);
        sizes.push(writer.desiredSize);
        writer.write(new Uint8Array(8)).catch(() => undefined);
        sizes.push(writer.desiredSize);
        const held = await pending(writer.ready);
        // the sink never finishes the chunk it has, and an abort waits for it: the queue is let go of at once
        const aborted = pending(writer.abort("done"));
        sizes.push(writer.desiredSize);
        return JSON.stringify({ sizes, held, aborted: await aborted });
    }
}
