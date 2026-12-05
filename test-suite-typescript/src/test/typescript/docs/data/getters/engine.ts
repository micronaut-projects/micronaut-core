import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { Bindable } from "java:io.micronaut.core.bind.annotation";
import { Min, NotBlank } from "java:jakarta.validation.constraints";
import { provided } from "micronaut";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "DataTest" })
// tag::getters[]
@ConfigurationProperties("my.engine")
export abstract class EngineConfig {
    @Bindable({ defaultValue: "Ford" })
    @NotBlank
    getManufacturer(): string {
        return provided();
    }

    @Min(1)
    getCylinders(): int {
        return provided();
    }
}
// end::getters[]
