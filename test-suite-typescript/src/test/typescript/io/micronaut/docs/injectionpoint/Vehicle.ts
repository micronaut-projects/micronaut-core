import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Cylinders } from "./Cylinders";
import { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleInjectinoPointSpec" })
// tag::class[]
@Singleton
export class Vehicle {

    constructor(@Cylinders({ value: 6 }) private readonly engine: Engine) {
    }

    start(): string {
        return this.engine.start();
    }
}
// end::class[]
