import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehicleEventsFactory" })
@Singleton
export class Vehicle {
    constructor(private readonly engine: Engine) {
    }

    start(): string {
        return this.engine.start();
    }

    getEngine(): Engine {
        return this.engine;
    }
}
