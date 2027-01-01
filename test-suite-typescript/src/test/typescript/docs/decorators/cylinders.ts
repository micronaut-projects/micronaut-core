import { Requires } from "java:io.micronaut.context.annotation";
// tag::annotation[]
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";
import type { int } from "micronaut";

const Fast = annotation(Qualifier); // <1>
const Cylinders = annotation<{ value: int; description?: string }>(Qualifier); // <2>

// end::annotation[]
@Requires({ property: "spec.name", value: "DecoratorsTest" })
// tag::annotation[]
@Singleton
@Cylinders({ value: 8, description: "a V8" })
export class V8Engine implements Engine {
}
// end::annotation[]

export interface Engine {
}

@Requires({ property: "spec.name", value: "DecoratorsTest" })
@Singleton
@Fast
export class ElectricEngine implements Engine {
}

// The qualifiers select the engines
@Requires({ property: "spec.name", value: "DecoratorsTest" })
@Singleton
export class Garage {
    constructor(
            @Cylinders({ value: 8, description: "a V8" }) readonly v8: Engine,
            @Fast readonly fast: Engine) {
    }
}
