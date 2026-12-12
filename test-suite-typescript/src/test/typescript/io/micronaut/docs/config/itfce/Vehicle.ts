import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleItfceSpec" })
@Singleton
export class Vehicle {
    constructor(private readonly engine: Engine) { // <6>
    }

    start(): string {
        return this.engine.start();
    }

    getEngine(): Engine {
        return this.engine;
    }
}
