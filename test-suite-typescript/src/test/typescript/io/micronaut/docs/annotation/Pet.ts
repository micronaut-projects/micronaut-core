import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

// tag::class[]
@Serdeable
export class Pet {
    constructor(public name: string, public age: int) {
    }
}
// end::class[]
