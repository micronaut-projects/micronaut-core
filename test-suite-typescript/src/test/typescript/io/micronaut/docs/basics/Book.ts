import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    constructor(public title: string) {
    }
}
