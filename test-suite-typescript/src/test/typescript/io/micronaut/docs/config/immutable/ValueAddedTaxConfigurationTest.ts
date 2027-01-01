import { BeanContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { BigDecimal } from "java:java.math";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ValueAddedTaxConfiguration } from "./ValueAddedTaxConfiguration";

@Property({ name: "spec.name", value: "ValueAddedTaxConfigurationTest" })
@Property({ name: "vat.percentage", value: "21.0" })
@MicronautTest({ startApplication: false })
export class ValueAddedTaxConfigurationTest {

    @Inject
    private beanContext!: BeanContext;

    @Test
    immutableConfigurationViaJavaRecords(): void {
        Assertions.assertTrue(this.beanContext.containsBean(ValueAddedTaxConfiguration));
        Assertions.assertEquals(new BigDecimal("21.0"), this.beanContext.getBean(ValueAddedTaxConfiguration).percentage);
    }
}
