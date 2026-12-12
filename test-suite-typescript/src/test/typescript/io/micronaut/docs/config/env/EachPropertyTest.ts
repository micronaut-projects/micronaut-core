import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { DataSourceConfiguration } from "./DataSourceConfiguration";

@MicronautTest
// tag::config[]
@Property({ name: "test.datasource.one.url", value: "jdbc:mysql://localhost/one" })
@Property({ name: "test.datasource.two.url", value: "jdbc:mysql://localhost/two" })
// end::config[]
export class EachPropertyTest {

    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testEachProperty(): void {
        // tag::beans[]
        const beansOfType = this.applicationContext.getBeansOfType(DataSourceConfiguration);
        Assertions.assertEquals(2, beansOfType.size()); // <1>

        const firstConfig = this.applicationContext.getBean(
                DataSourceConfiguration,
                Qualifiers.byName("one") // <2>
        );

        Assertions.assertEquals(new URI("jdbc:mysql://localhost/one"), firstConfig.url);
        // end::beans[]
    }
}
