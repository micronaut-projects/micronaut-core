// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Vehicle {
    constructor(make: string, model: string);
    constructor(make: string, model: string, axles: int); // <1>
    constructor(readonly make: string, readonly model: string, readonly axles: int = 2) {
    }
}
// end::class[]
