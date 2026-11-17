import { CrankShaft } from "./CrankShaft";
import { Engine } from "./Engine";

// tag::class[]
export class V6Engine implements Engine {
    private readonly cylinders = 6;

    constructor(private readonly crankShaft: CrankShaft) {
    }

    start(): string {
        return "Starting V6";
    }
}
// end::class[]
