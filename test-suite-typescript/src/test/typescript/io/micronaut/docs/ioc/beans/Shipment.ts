// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected({ constructors: true }) // <1>
export class Shipment {
    constructor(item: string);
    constructor(item: string, quantity: int); // <2>
    constructor(readonly item: string, readonly quantity: int = 1) {
    }
}
// end::class[]
