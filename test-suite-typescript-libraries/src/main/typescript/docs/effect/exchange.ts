import { PreDestroy } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { Context, Effect, Layer, ManagedRuntime } from "effect";

/** Where the rates come from: a client of another service in an application. */
@Singleton
export class RateTable {
    async rate(currency: string): Promise<number> {
        return currency === "CZK" ? 25 : 1;
    }
}

// tag::service[]
export class Rates extends Context.Service<Rates, {
    readonly of: (currency: string) => Effect.Effect<number>;
}>()("docs/effect/Rates") {} // <1>

const convert = (amount: number, currency: string) => Effect.gen(function* () {
    const rates = yield* Rates;
    return amount * (yield* rates.of(currency));
});

@Singleton
export class Exchange {
    private readonly runtime: ManagedRuntime.ManagedRuntime<Rates, never>;

    constructor(table: RateTable) {
        this.runtime = ManagedRuntime.make(Layer.succeed(Rates, { // <2>
            of: (currency) => Effect.promise(() => table.rate(currency)),
        }));
    }

    async convert(amount: number, currency: string): Promise<number> {
        return this.runtime.runPromise(convert(amount, currency)); // <3>
    }

    @PreDestroy
    async close(): Promise<void> {
        await this.runtime.dispose(); // <4>
    }
}
// end::service[]
