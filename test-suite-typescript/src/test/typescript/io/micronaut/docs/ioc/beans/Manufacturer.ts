import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Manufacturer {
    constructor(public id: string | null, public name: string) {
    }
}
