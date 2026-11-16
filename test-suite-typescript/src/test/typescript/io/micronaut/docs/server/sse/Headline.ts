import { Serdeable } from "java:io.micronaut.serde.annotation";

// tag::class[]
@Serdeable
export class Headline {
    constructor(public title: string, public description: string) {
    }
}
// end::class[]
