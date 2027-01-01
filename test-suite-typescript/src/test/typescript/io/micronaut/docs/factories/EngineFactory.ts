import { Factory } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { CrankShaft } from "./CrankShaft";
import { Engine } from "./Engine";
import { V8Engine } from "./V8Engine";

// tag::class[]
@Factory
export class EngineFactory {

    @Singleton
    v8Engine(crankShaft: CrankShaft): Engine {
        return new V8Engine(crankShaft);
    }
}
// end::class[]
