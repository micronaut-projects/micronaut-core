import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { EngineConfig } from "./EngineConfig";

@Requires({ property: "spec.name", value: "VehicleItfceSpec" })
@Singleton
export class Engine {
    constructor(private readonly config: EngineConfig) { // <1>
    }

    getCylinders(): int {
        return this.config.getCylinders();
    }

    start(): string { // <2>
        return this.getConfig().getManufacturer() + " Engine Starting V" + this.getConfig().getCylinders() +
                " [rodLength=" + (this.getConfig().getCrankShaft().getRodLength().orElse(6) ?? 6).toFixed(1) + "]";
    }

    getConfig(): EngineConfig {
        return this.config;
    }
}
