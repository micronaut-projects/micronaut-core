import type { int } from "micronaut";

// tag::class[]
export interface Engine { // <1>
    getCylinders(): int;
    start(): string;
}
// end::class[]
