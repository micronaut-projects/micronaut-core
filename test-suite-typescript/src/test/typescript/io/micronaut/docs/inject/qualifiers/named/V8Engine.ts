import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
export class V8Engine implements Engine { // <3>
    start(): string {
        return "Starting V8";
    }

    getCylinders(): int {
        return 8;
    }
}
// end::class[]
