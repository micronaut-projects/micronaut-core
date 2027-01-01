import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Headline {
    constructor(public text: string) {
    }
}
