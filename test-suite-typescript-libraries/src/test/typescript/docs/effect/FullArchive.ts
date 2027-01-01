import { Replaces, Requires } from "java:io.micronaut.context.annotation";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";
import { Archive } from "./reports";

export const REQUESTS = 20;

/** Counts the requests for reports as they arrive. */
@Requires({ property: "spec.name", value: "EffectTest" })
@ServerFilter("/reports/**")
export class Arrivals {
    count = 0;

    @RequestFilter
    arrived(): void {
        this.count++;
    }
}

/**
 * Finishes no report before all requests have arrived. Those that have a permit keep it until then, so that every other
 * one waits for a permit that the fiber of another request releases.
 */
@Requires({ property: "spec.name", value: "EffectTest" })
@Replaces(Archive)
@Singleton
export class FullArchive extends Archive {
    started = 0;
    /** The requests that had no permit when the last one had arrived. */
    waiting = 0;

    constructor(private readonly arrivals: Arrivals) {
        super();
    }

    async write(name: string): Promise<string> {
        this.started++;
        const deadline = Date.now() + 10_000;
        while (this.arrivals.count < REQUESTS) {
            if (Date.now() > deadline) {
                throw new Error(`Only ${this.arrivals.count} requests arrived`);
            }
            await new Promise((resolve) => setTimeout(resolve, 5));
        }
        this.waiting = Math.max(this.waiting, REQUESTS - this.started);
        return super.write(name);
    }
}
