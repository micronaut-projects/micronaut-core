// tag::imports[]
import { Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
// end::imports[]
import { Engine } from "./Engine";
import { EngineConfig } from "./EngineConfig";

// tag::class[]
@Factory
export class EngineFactory {

    @Singleton
    buildEngine(engineConfig: EngineConfig): Engine {
        return engineConfig.builder.build(engineConfig.crankShaft, engineConfig.sparkPlug);
    }
}
// end::class[]
