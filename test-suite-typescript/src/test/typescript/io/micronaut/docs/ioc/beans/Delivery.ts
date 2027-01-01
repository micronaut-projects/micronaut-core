// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected({ constructors: true }) // <1>
export class Delivery {
    constructor();
    constructor(address: string);
    constructor(public address: string = "unknown") {
    }
}
// end::class[]
