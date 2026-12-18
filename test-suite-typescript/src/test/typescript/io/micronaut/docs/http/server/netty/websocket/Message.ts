import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Message {
    constructor(public text: string) {
    }

    toString(): string {
        return `Message{text='${this.text}'}`;
    }
}
