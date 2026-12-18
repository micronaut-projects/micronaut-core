import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { LocalDate } from "java:java.time";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// The Java test starts a context with a map as the value of myapp.updatedAt, which binds the configuration class.
// A test of TypeScript is given its context and names the three values one by one, which Micronaut converts where
// the property is asked for as a date, and does not take for a value of the property where it binds the class.
//tag::configSpec[]
//tag::runContext[]
@MicronautTest
@Property({ name: "myapp.updatedAt.day", value: "28" }) // <1>
@Property({ name: "myapp.updatedAt.month", value: "10" })
@Property({ name: "myapp.updatedAt.year", value: "1982" })
//end::runContext[]
export class MyConfigurationPropertiesSpec {

    @Inject
    private ctx!: ApplicationContext;

    @Test
    testConvertDateFromMap(): void {
        const updatedAt = this.ctx.getProperty("myapp.updated-at", LocalDate);

        const expectedDate = LocalDate.of(1982, 10, 28);
        Assertions.assertEquals(expectedDate, updatedAt.get());
    }
}
//end::configSpec[]
