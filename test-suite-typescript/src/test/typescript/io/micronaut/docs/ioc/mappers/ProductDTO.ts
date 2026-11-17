// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class ProductDTO {
    constructor(readonly name: string, readonly price: string, readonly distributor: string) {
    }
}
// end::class[]
