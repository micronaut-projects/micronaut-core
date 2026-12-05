import type { int } from "micronaut";
import { Engine } from "./Engine";

// tag::class[]
export class V8Engine implements Engine {
    private readonly cylinders: int = 8;

    constructor(private rodLength: number) { // <1>
    }

    start(): string {
        return "Starting V" + this.getCylinders() + " [rodLength=" + this.getRodLength() + "]";
    }

    getCylinders(): int {
        return this.cylinders;
    }

    getRodLength(): number {
        return this.rodLength;
    }

    setRodLength(rodLength: number): void {
        this.rodLength = rodLength;
    }
}
// end::class[]
