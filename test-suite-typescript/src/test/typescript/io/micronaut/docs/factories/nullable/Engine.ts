import type { int } from "micronaut";

// tag::class[]
export interface Engine {
    getCylinders(): int | null;
}
// end::class[]
