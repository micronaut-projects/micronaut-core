// tag::imports[]
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "VehiclePropertiesSpec" })
// tag::class[]
@ConfigurationProperties("my.engine") // <1>
export class EngineConfig {

    @NotBlank // <2>
    manufacturer: string = "Ford"; // <3>

    @Min(1)
    cylinders: int = 0;

    constructor(readonly crankShaft: CrankShaft) {
    }
}

@ConfigurationProperties("my.engine.crank-shaft")
export class CrankShaft { // <4>

    rodLength: number | null = null; // <5>
}
// end::class[]
