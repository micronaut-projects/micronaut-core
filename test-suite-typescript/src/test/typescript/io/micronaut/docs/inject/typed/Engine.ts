import type { int } from "micronaut";

// tag::class[]
export abstract class Engine {
    abstract getCylinders(): int;
    abstract start(): string;
}
// end::class[]
