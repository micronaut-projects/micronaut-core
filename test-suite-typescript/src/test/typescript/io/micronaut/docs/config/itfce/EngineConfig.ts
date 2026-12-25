// tag::imports[]
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Min, NotBlank, NotNull } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";
import type { int, JavaOptional } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "VehicleItfceSpec" })
// tag::class[]
@ConfigurationProperties("my.engine") // <1>
export abstract class EngineConfig {

    @Bindable({ defaultValue: "Ford" }) // <2>
    @NotBlank // <3>
    getManufacturer(): string {
        return provided();
    }

    @Min(1)
    getCylinders(): int {
        return provided();
    }

    @NotNull
    getCrankShaft(): CrankShaft { // <4>
        return provided();
    }
}

@ConfigurationProperties("my.engine.crank-shaft")
export abstract class CrankShaft { // <5>
    getRodLength(): JavaOptional<number> { // <6>
        return provided();
    }
}
// end::class[]
