// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
// end::imports[]

// tag::class[]
@Serdeable
export class Message {
    constructor(readonly text: string) {
    }
}
// end::class[]
