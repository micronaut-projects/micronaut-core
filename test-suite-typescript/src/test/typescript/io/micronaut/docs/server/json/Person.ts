import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Person {
    age: int = 0;

    constructor(public firstName: string, public lastName: string) {
    }
}
