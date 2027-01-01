import type { int } from "micronaut";

// no data class: an error response cannot be read as one, as it cannot be read as the OtherError of the Java example
export class OtherError {
    constructor(public status: int, public error: string, public message: string, public path: string) {
    }
}
