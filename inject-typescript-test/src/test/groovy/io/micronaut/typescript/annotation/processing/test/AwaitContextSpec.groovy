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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.micronaut.typescript.annotation.processing.test.fixture.CarriedAroundInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.Carrying

import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * The propagated context of a call follows each of its functions across what they await: a function goes on after
 * an {@code await} with the context it was called with, whichever call settled what it waited for.
 */
class AwaitContextSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String PROBE = '''\
import { Singleton } from "java:jakarta.inject";
import { CarriedAround, Carrying } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

function gated<T>(): { gate: Promise<T>, open: (value: T) => void, fail: (reason: Error) => void } {
    let open!: (value: T) => void;
    let fail!: (reason: Error) => void;
    const gate = new Promise<T>((resolve, reject) => { open = resolve; fail = reject; });
    return { gate, open, fail };
}

@Singleton
export class Advised {
    // advice calls the method with a context of its own, for the call and no longer
    @CarriedAround("advised")
    async work(gate: Promise<void>): Promise<string> {
        const before = Carrying.label();
        await gate;
        return before + Carrying.label();
    }
}

@Singleton
export class Probe {
    constructor(private readonly advised: Advised) {
    }

    // advice around a method that waits: the method keeps what the advice set, and its caller does not get it
    async around(): Promise<string> {
        const { gate, open } = gated<void>();
        const work = this.advised.work(gate);
        const between = Carrying.label();
        Carrying.within("c", () => open());
        return `${await work},${between},${Carrying.label()}`;
    }

    // a loop with a label, a turn that is skipped and one that ends the loop, and a generator that yields nothing
    async skipped(): Promise<string> {
        const { gate, open } = gated<void>();
        const beats = async function* (): AsyncGenerator<void> {
            for (let beat = 0; beat < 4; beat++) {
                await gate;
                yield;
            }
        };
        const walk = async (): Promise<string> => {
            const seen: string[] = [];
            let turn = 0;
            turns: for await (const beat of beats()) {
                turn++;
                if (turn === 1) continue turns;
                seen.push(turn + Carrying.label());
                if (turn === 3) break turns;
            }
            if (turn > 0) for await (const beat of beats()) seen.push("x" + Carrying.label())
            return seen.join(" ") + " end" + Carrying.label();
        };
        const a = Carrying.within("a", walk);
        const b = Carrying.within("b", walk);
        Carrying.within("c", () => open());
        return `${await a},${await b},${Carrying.label()}`;
    }

    // two calls wait for one promise, which a third settles
    async shared(): Promise<string> {
        const { gate, open } = gated<void>();
        const wait = async (): Promise<string> => {
            await gate;
            return Carrying.label();
        };
        const a = Carrying.within("a", wait);
        const b = Carrying.within("b", wait);
        Carrying.within("c", () => open());
        return `${await a},${await b},${Carrying.label()}`;
    }

    // a context that is set for one function is that function's alone
    async scoped(): Promise<string> {
        const inner = async (): Promise<string> => {
            await Promise.resolve();
            return Carrying.label();
        };
        const seen = await Carrying.within("inner", inner);
        return `${seen},${Carrying.label()}`;
    }

    // what is awaited is refused: the catch and the finally go on as the function began
    async refused(): Promise<string> {
        const { gate, fail } = gated<void>();
        const last: string[] = [];
        const wait = async (): Promise<string> => {
            try {
                await gate;
                return "not refused";
            } catch (e) {
                return Carrying.label();
            } finally {
                last.push(Carrying.label());
            }
        };
        const a = Carrying.within("a", wait);
        const b = Carrying.within("b", wait);
        Carrying.within("c", () => fail(new Error("no")));
        return `${await a},${await b},${last.join("")},${Carrying.label()}`;
    }

    // the awaits a loop makes for itself, and those of the generator it reads
    async iterated(): Promise<string> {
        const { gate, open } = gated<void>();
        const ticks = async function* (): AsyncGenerator<string> {
            yield "1" + Carrying.label();
            await gate;
            yield "2" + Carrying.label();
        };
        const walk = async (): Promise<string> => {
            const seen: string[] = [];
            for await (const tick of ticks()) {
                seen.push(tick + Carrying.label());
            }
            seen.push("end" + Carrying.label());
            return seen.join(" ");
        };
        const a = Carrying.within("a", walk);
        const b = Carrying.within("b", walk);
        Carrying.within("c", () => open());
        return `${await a},${await b},${Carrying.label()}`;
    }

    // a generator that is first asked for a turn after its reader has waited, and one that hands its turns to another
    async read(): Promise<string> {
        const { gate, open } = gated<void>();
        const one = async function* (): AsyncGenerator<string> {
            yield "1" + Carrying.label();
        };
        const both = async function* (): AsyncGenerator<string> {
            await gate;
            yield* one();
            // an iterable that is not asynchronous, whose values are waited for
            yield* (function* () { yield Promise.resolve("2" + Carrying.label()); })() as unknown as Iterable<string>;
        };
        const walk = async (): Promise<string> => {
            await gate;
            const seen: string[] = [];
            for await (const step of one()) seen.push(step + Carrying.label());
            for await (const step of both()) seen.push(step + Carrying.label());
            for await (const step of new Set([Promise.resolve("3")])) seen.push(step + Carrying.label());
            for await (const step of [Promise.resolve("4")]) seen.push(step + Carrying.label());
            return seen.join(" ");
        };
        const a = Carrying.within("a", walk);
        const b = Carrying.within("b", walk);
        Carrying.within("c", () => open());
        return `${await a},${await b},${Carrying.label()}`;
    }

    // a turn that goes on with a loop around the one it is of, or leaves that one, once the generator has ended with a
    // wait for a promise that another call settles
    async left(): Promise<string> {
        const { gate, open } = gated<void>();
        const steps = async function* (): AsyncGenerator<number> {
            try {
                yield 1;
                yield 2;
            } finally {
                await gate;
            }
        };
        const next = (seen: string[], turn: number): number => {
            seen.push("n" + Carrying.label());
            return turn + 1;
        };
        const walk = async (): Promise<string> => {
            const seen: string[] = [];
            turns: for (let turn = 0; turn < 2; turn = next(seen, turn)) {
                seen.push(turn + Carrying.label());
                for await (const step of steps()) for await (const again of [step]) if (again === 2) continue turns;
            }
            around: {
                for await (const step of steps()) {
                    break around;
                }
            }
            seen.push("left" + Carrying.label());
            const found = async (): Promise<string> => {
                for await (const step of steps()) {
                    return "found" + Carrying.label();
                }
                return "none";
            };
            return seen.concat(await found(), "end" + Carrying.label()).join(" ");
        };
        const a = Carrying.within("a", walk);
        const b = Carrying.within("b", walk);
        Carrying.within("c", () => { setTimeout(() => open(), 20); });
        return `${await a},${await b},${Carrying.label()}`;
    }

    // a generator that waits for what it returns lets go of its context while it does
    async returned(): Promise<string> {
        const first = gated<void>();
        const last = gated<string>();
        const ending = async function* (): AsyncGenerator<string, string> {
            await first.gate;
            return last.gate;
        };
        const seen: string[] = [];
        const end = Carrying.within("a", () => ending().next());
        const after = first.gate.then(() => Promise.resolve()).then(() => { seen.push(Carrying.label()); });
        Carrying.within("c", () => first.open());
        await after;
        last.open("end");
        return `${(await end).value},${seen.join(" ")},${Carrying.label()}`;
    }

    // the forms an await is written in: as the body of an arrow, inside another, and on lines that end with no semicolon
    async written(): Promise<string> {
        const { gate, open } = gated<string>();
        const brief = async (): Promise<string> => (await gate) + Carrying.label();
        const twice = async (text: Promise<string>): Promise<string> => await text + Carrying.label();
        const lines = async (): Promise<string> => {
            const before = Carrying.label()
            await gate
            const nested = await twice(brief())
            return before + nested + Carrying.label()
        };
        const a = Carrying.within("a", lines);
        const b = Carrying.within("b", lines);
        Carrying.within("c", () => open("-"));
        return `${await a},${await b},${Carrying.label()}`;
    }

    // many calls that wait for each other's promises
    async crowded(): Promise<string> {
        const gates = Array.from({ length: 16 }, () => gated<void>());
        const calls = gates.map((_, i) => Carrying.within("n" + i, async (): Promise<string> => {
            for (let step = 0; step < 5; step++) {
                await gates[(i + step) % gates.length].gate;
                if (Carrying.label() !== "n" + i) {
                    return `step ${step} of ${i} went on as ${Carrying.label()}`;
                }
            }
            return "kept";
        }));
        gates.forEach((gated, i) => Carrying.within("opener" + i, () => gated.open()));
        const results = new Set(await Promise.all(calls));
        return `${[...results].join("; ")},${Carrying.label()}`;
    }
}
'''

    void "a function goes on after an await with the context it was called with"() {
        given:
        ApplicationContext context = buildContext(PROBE, [:])
        context.registerSingleton(new CarriedAroundInterceptor())
        def probe = getBean(context, "app.Probe")

        expect: "each of two calls that waited for one promise has its own context, and so has the call that made them"
        within("outer") { probe.shared() } == "a,b,outer"

        and: "a context set around one function is kept to it, and is not that of its caller afterwards"
        within("outer") { probe.scoped() } == "inner,outer"

        and: "a catch and a finally go on as the function began"
        within("outer") { probe.refused() } == "a,b,ab,outer"

        and: "a loop over what is awaited, and the generator it reads"
        within("outer") { probe.iterated() } == "1aa 2aa enda,1bb 2bb endb,outer"

        and: "a generator first asked for a turn after a wait, one that hands its turns to another, and iterables that are not asynchronous"
        within("outer") { probe.read() } == "1aa 1aa 2aa 3a 4a,1bb 1bb 2bb 3b 4b,outer"

        and: "a turn that goes on with a loop around its own or leaves it, and one that returns"
        within("outer") { probe.left() } == "0a na 1a na lefta founda enda,0b nb 1b nb leftb foundb endb,outer"

        and: "a generator that waits for what it returns, while which another call runs"
        within("outer") { probe.returned() } == "end,outer,outer"

        and: "an await that is the body of an arrow, one inside another, and lines with no semicolon"
        within("outer") { probe.written() } == "a-aaa,b-bbb,outer"

        and: "advice around a method that waits: what it set is the method's after the wait, and not its caller's"
        within("outer") { probe.around() } == "advisedadvised,outer,outer"

        and: "a loop with a label, turns that are skipped and ended, a loop with no block, a yield of nothing"
        within("outer") { probe.skipped() } == "2a 3a xa xa xa xa enda,2b 3b xb xb xb xb endb,outer"

        and: "sixteen calls that each wait for five promises of the others"
        within("outer") { probe.crowded() } == "kept,outer"

        cleanup:
        context?.close()
    }

    void "a call with no context goes on with none, and leaves the thread that made it as it was"() {
        given:
        ApplicationContext context = buildContext(PROBE, [:])
        context.registerSingleton(new CarriedAroundInterceptor())
        def probe = getBean(context, "app.Probe")

        expect:
        Carrying.label() == "none"
        probe.shared().toCompletableFuture().get(10, TimeUnit.SECONDS) == "a,b,none"
        probe.refused().toCompletableFuture().get(10, TimeUnit.SECONDS) == "a,b,ab,none"
        Carrying.label() == "none"

        and: "a call that follows has the context of its own"
        within("later") { probe.scoped() } == "inner,later"
        Carrying.label() == "none"

        cleanup:
        context?.close()
    }

    void "a function keeps its context where the context is propagated by scoped values"() {
        given:
        PropagatedContextConfiguration.set(PropagatedContextConfiguration.Mode.SCOPED_VALUE)
        ApplicationContext context = buildContext(PROBE, [:])
        context.registerSingleton(new CarriedAroundInterceptor())
        def probe = getBean(context, "app.Probe")

        expect: "what binds a context to the thread from one call to a later one is there in that mode too"
        within("outer") { probe.shared() } == "a,b,outer"
        within("outer") { probe.refused() } == "a,b,ab,outer"
        within("outer") { probe.around() } == "advisedadvised,outer,outer"
        within("outer") { probe.read() } == "1aa 1aa 2aa 3a 4a,1bb 1bb 2bb 3b 4b,outer"
        within("outer") { probe.crowded() } == "kept,outer"
        probe.scoped().toCompletableFuture().get(10, TimeUnit.SECONDS) == "inner,none"
        Carrying.label() == "none"

        cleanup:
        context?.close()
        PropagatedContextConfiguration.reset()
    }

    private static String within(String label, Closure<Object> call) {
        Carrying.within(label, { call.call() } as Supplier).toCompletableFuture().get(10, TimeUnit.SECONDS)
    }
}
