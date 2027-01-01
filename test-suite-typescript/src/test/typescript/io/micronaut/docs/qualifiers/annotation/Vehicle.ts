import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Engine } from "./Engine";
import { V8 } from "./V8";

@Requires({ property: "spec.name", value: "VehicleQualifiersAnnotationSpec" })
// tag::class[]
@Singleton
export class Vehicle {
    private readonly engine: Engine;

    // tag::constructor[]
    constructor(@V8 engine: Engine) {
        this.engine = engine;
    }
    // end::constructor[]

    start(): string {
        return this.engine.start(); // <5>
    }
}
// end::class[]
