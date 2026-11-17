import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

// tag::class[]
@Introspected({ accessKind: Introspected.AccessKind.FIELD })
export class User {
    age: int = 18; // <2>

    constructor(readonly name: string) { // <1>
    }
}
// end::class[]
