import { CrankShaft } from "./CrankShaft";
import { Engine } from "./Engine";

// tag::class[]
export class V8Engine implements Engine {
    private readonly cylinders = 8;

    constructor(private readonly crankShaft: CrankShaft) {
    }

    start(): string {
        return "Starting V8";
    }
}
// end::class[]
