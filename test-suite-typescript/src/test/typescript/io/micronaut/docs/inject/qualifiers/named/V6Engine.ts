import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";

// tag::class[]
@Singleton
export class V6Engine implements Engine { // <2>
    start(): string {
        return "Starting V6";
    }

    getCylinders(): int {
        return 6;
    }
}
// end::class[]
