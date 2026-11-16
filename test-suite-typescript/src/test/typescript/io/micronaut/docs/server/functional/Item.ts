import { Introspected } from "java:io.micronaut.core.annotation";
import type { long } from "micronaut";

/**
 * An item of the documentation examples.
 */
@Introspected
export class Item {
    constructor(readonly id: long, readonly name: string) {
    }
}
