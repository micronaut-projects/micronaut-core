import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Cylinders } from "./Cylinders";
import type { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleAnnotationMemberSpec" })
// tag::class[]
@Singleton
export class Vehicle {
    private readonly engine: Engine;

    // tag::constructor[]
    constructor(@Cylinders({ value: 8 }) engine: Engine) {
        this.engine = engine;
    }
    // end::constructor[]

    start(): string {
        return this.engine.start();
    }
}
// end::class[]
