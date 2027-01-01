// tag::imports[]
import { Named, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
// end::imports[]

// tag::class[]
@Singleton
export class V8Engine {
    constructor(@Named("V8") private readonly cylinders: int) { // <1>
    }

    getCylinders(): int {
        return this.cylinders;
    }
}
// end::class[]
