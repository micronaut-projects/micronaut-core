import { Property, Value } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Reception } from "./fields";

// The fields of a test are injected as those of a bean are, before the first method of the test runs.
// tag::test[]
@MicronautTest
@Property({ name: "reception.sign", value: "Good morning" })
export class FieldsTest {
    @Inject
    private reception!: Reception;

    @Value("${reception.sign}")
    private sign!: string;

    @Test
    receives(): void {
        Assertions.assertEquals("Good morning", this.sign);
        Assertions.assertEquals("Good morning. Hello Sam", this.reception.receive("Sam"));
        Assertions.assertTrue(this.reception instanceof Reception);
    }
}
// end::test[]
