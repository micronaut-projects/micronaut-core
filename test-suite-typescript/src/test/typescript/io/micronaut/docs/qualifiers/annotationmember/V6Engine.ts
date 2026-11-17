import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Cylinders } from "./Cylinders";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
@Cylinders({ value: 6, description: "6-cylinder V6 engine" }) // <1>
export class V6Engine implements Engine { // <2>

    getCylinders(): int {
        return 6;
    }

    start(): string {
        return "Starting V6";
    }
}
// end::class[]
