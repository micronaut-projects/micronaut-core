import { Requires } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Engine } from "./Engine";
import { EngineConfig } from "./EngineConfig";

@Requires({ property: "spec.name", value: "VehicleMapFormatSpec" })
// tag::class[]
@Singleton
export class EngineImpl implements Engine {

    @Inject
    config!: EngineConfig;

    getSensors(): Map<int, string> {
        return this.config.sensors;
    }

    start(): string {
        return "Engine Starting V" + this.getConfig().cylinders +
               " [sensors=" + this.getSensors().size + "]";
    }

    getConfig(): EngineConfig {
        return this.config;
    }
}
// end::class[]
