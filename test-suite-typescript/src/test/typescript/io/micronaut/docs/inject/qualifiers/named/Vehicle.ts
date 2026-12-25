import { Requires } from "java:io.micronaut.context.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import type { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleQualifiersNamedSpec" })
// tag::class[]
@Singleton
export class Vehicle {
    private readonly engine: Engine;

    constructor(@Named("v8") engine: Engine) { // <4>
        this.engine = engine;
    }

    start(): string {
        return this.engine.start(); // <5>
    }
}
// end::class[]
