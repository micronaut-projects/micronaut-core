import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "DataTest" })
// tag::constructor[]
@ConfigurationProperties("my.engine")
export class EngineConfig {
    constructor(
            @Bindable({ defaultValue: "Ford" }) @NotBlank readonly manufacturer: string,
            @Min(1) readonly cylinders: int,
            readonly crankShaft: CrankShaft) { // <1>
    }
}

// end::constructor[]
@Requires({ property: "spec.name", value: "DataTest" })
// tag::constructor[]
@ConfigurationProperties("my.engine.crank-shaft")
export class CrankShaft {
    constructor(readonly rodLength: number | null) {
    }
}
// end::constructor[]
