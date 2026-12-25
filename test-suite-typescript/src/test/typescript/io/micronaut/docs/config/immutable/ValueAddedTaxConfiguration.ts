// tag::imports[]
import { ConfigurationProperties, Requires } from "java:io.micronaut.context.annotation";
import { NotNull } from "java:jakarta.validation.constraints";
import { BigDecimal } from "java:java.math";
// end::imports[]

@Requires({ property: "spec.name", value: "ValueAddedTaxConfigurationTest" })
// tag::class[]
@ConfigurationProperties("vat")
export class ValueAddedTaxConfiguration {
    constructor(@NotNull readonly percentage: BigDecimal) { // <1>
    }
}
// end::class[]
