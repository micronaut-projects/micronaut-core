import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleFactoriesSpec" })
// tag::class[]
@Singleton
export class Vehicle {
    constructor(readonly engine: Engine) {
    }

    start(): string {
        return this.engine.start();
    }
}
// end::class[]
