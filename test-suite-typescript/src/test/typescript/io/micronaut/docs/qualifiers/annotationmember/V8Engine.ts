import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Cylinders } from "./Cylinders";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
@Cylinders({ value: 8, description: "8-cylinder V8 engine" }) // <1>
export class V8Engine implements Engine { // <2>
    getCylinders(): int {
        return 8;
    }

    start(): string {
        return "Starting V8";
    }
}
// end::class[]
