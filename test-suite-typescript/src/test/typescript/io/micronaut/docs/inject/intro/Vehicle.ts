import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleIntroSpec" })
// tag::class[]
@Singleton
export class Vehicle {
    private readonly engine: Engine;

    constructor(engine: Engine) { // <3>
        this.engine = engine;
    }

    start(): string {
        return this.engine.start();
    }
}
// end::class[]
