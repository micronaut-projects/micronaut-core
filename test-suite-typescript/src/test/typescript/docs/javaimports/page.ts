// tag::page[]
import type { int } from "micronaut";

export class Page {
    constructor(readonly number: int, readonly size: int) {
    }
}
// end::page[]
