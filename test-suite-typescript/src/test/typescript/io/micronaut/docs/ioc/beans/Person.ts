// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::class[]
@Introspected
export class Person {
    age: int = 18;

    constructor(public name: string) {
    }
}
// end::class[]
