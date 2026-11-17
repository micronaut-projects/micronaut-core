import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
export class V8Engine implements Engine { // <2>
    private readonly cylinders: int = 8;

    getCylinders(): int {
        return this.cylinders;
    }

    start(): string {
        return "Starting V8";
    }
}
// end::class[]
