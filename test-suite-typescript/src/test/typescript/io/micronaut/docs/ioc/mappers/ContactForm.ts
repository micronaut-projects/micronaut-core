import { Introspected } from "java:io.micronaut.core.annotation";

//tag::class[]
@Introspected
export class ContactForm {
    constructor(readonly firstName: string, readonly lastName: string) {
    }
}
//end::class[]
