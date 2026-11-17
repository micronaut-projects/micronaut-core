import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton // <2>
export class V8Engine implements Engine {
    private readonly cylinders: int = 8;

    start(): string {
        return "Starting V8";
    }

    getCylinders(): int {
        return this.cylinders;
    }
}
// end::class[]
