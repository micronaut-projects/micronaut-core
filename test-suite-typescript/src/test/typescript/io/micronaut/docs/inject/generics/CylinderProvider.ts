import type { int } from "micronaut";

// tag::class[]
export interface CylinderProvider {
    getCylinders(): int;
}
// end::class[]
