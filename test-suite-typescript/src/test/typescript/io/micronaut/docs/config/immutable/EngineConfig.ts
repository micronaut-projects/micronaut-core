// tag::imports[]
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Min, NotBlank, NotNull } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "VehicleImmutableSpec" })
// tag::class[]
@ConfigurationProperties("my.engine") // <1>
export class EngineConfig {

    constructor( // <2>
            @Bindable({ defaultValue: "Ford" }) @NotBlank readonly manufacturer: string, // <3>
            @Min(1) readonly cylinders: int, // <4>
            @NotNull readonly crankShaft: CrankShaft) {
    }
}

@ConfigurationProperties("my.engine.crank-shaft")
export class CrankShaft { // <5>

    constructor(readonly rodLength: number | null) { // <6>
    }
}
// end::class[]
