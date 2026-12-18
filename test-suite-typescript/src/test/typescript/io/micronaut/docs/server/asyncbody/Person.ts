import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Person {
    constructor(readonly name: string, readonly age: int) {
    }
}
