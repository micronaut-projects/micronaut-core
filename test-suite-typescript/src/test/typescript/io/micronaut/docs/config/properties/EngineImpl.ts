import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";
import { EngineConfig } from "./EngineConfig";

@Requires({ property: "spec.name", value: "VehiclePropertiesSpec" })
// tag::class[]
@Singleton
export class EngineImpl implements Engine {
    private readonly config: EngineConfig;

    constructor(config: EngineConfig) { // <1>
        this.config = config;
    }

    getCylinders(): int {
        return this.config.cylinders;
    }

    start(): string { // <2>
        return this.getConfig().manufacturer + " Engine Starting V" + this.getConfig().cylinders +
                " [rodLength=" + (this.getConfig().crankShaft.rodLength ?? 6).toFixed(1) + "]";
    }

    getConfig(): EngineConfig {
        return this.config;
    }
}
// end::class[]
