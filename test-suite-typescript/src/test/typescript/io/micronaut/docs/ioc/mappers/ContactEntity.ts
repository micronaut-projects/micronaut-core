import { Introspected } from "java:io.micronaut.core.annotation";
import type { long } from "micronaut";

//tag::class[]
@Introspected
export class ContactEntity {
    constructor(readonly id: long | null, readonly firstName: string, readonly lastName: string) {
    }
}
//end::class[]
