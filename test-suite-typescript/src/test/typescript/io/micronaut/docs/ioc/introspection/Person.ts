// tag::class[]
import { AccessorsStyle, Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
@AccessorsStyle({ readPrefixes: [""], writePrefixes: [""] }) // <1>
export class Person {
    constructor(public name: string, public age: int) { // <2>
    }
}
// end::class[]
