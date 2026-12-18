import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Book {
    constructor(public isbn: string, public title: string) {
    }
}
