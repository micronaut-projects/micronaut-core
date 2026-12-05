import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
export class V6Engine implements Engine { // <2>
    private readonly cylinders: int = 6;

    getCylinders(): int {
        return this.cylinders;
    }

    start(): string {
        return "Starting V6";
    }
}
// end::class[]
