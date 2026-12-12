// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Product {
    constructor(
        readonly name: string,
        readonly price: number,
        readonly manufacturer: string) {
    }
}
// end::class[]
