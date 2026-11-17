// tag::class[]
import { Creator, Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected({ constructors: true }) // <1>
export class Shipment {

    constructor(readonly item: string, readonly quantity: int) {
    }

    @Creator // <2>
    static of(item: string): Shipment {
        return new Shipment(item, 1);
    }
}
// end::class[]
