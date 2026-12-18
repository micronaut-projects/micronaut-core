// tag::imports[]
import { ConfigurationBuilder, ConfigurationProperties } from "java:io.micronaut.context.annotation";
// end::imports[]
import { CrankShaftBuilder } from "./CrankShaft";
import { EngineImplBuilder } from "./EngineImpl";
import { SparkPlugBuilder } from "./SparkPlug";

// tag::class[]
@ConfigurationProperties("my.engine") // <1>
export class EngineConfig {

    @ConfigurationBuilder({ prefixes: "with" }) // <2>
    builder: EngineImplBuilder = new EngineImplBuilder();

    @ConfigurationBuilder({ prefixes: "with", configurationPrefix: "crank-shaft" }) // <3>
    crankShaft: CrankShaftBuilder = new CrankShaftBuilder();

    @ConfigurationBuilder({ prefixes: "with", configurationPrefix: "spark-plug" }) // <4>
    sparkPlug: SparkPlugBuilder = new SparkPlugBuilder();
}
// end::class[]
