import { Bean } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Engine } from "./Engine";

// tag::class[]
@Singleton
@Bean({ typed: Engine }) // <1>
export class V8Engine extends Engine { // <2>
    start(): string {
        return "Starting V8";
    }

    getCylinders(): int {
        return 8;
    }
}
// end::class[]
