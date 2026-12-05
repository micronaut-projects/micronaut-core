import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Engine } from "./Engine";

@Requires({ property: "spec.name", value: "VehiclePropertiesSpec" })
@Singleton
export class Vehicle {
    private readonly engine: Engine;

    constructor(engine: Engine) { // <6>
        this.engine = engine;
    }

    start(): string {
        return this.engine.start();
    }

    getEngine(): Engine {
        return this.engine;
    }
}
