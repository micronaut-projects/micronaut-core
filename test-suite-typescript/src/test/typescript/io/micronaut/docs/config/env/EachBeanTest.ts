import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { DataSource } from "./DataSourceFactory";

@MicronautTest
// tag::config[]
@Property({ name: "test.datasource.one.url", value: "jdbc:mysql://localhost/one" })
@Property({ name: "test.datasource.two.url", value: "jdbc:mysql://localhost/two" })
// end::config[]
export class EachBeanTest {

    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testEachBean(): void {
        // tag::beans[]
        const beansOfType = this.applicationContext.getBeansOfType(DataSource);
        Assertions.assertEquals(2, beansOfType.size()); // <1>

        const firstConfig = this.applicationContext.getBean(
                DataSource,
                Qualifiers.byName("one") // <2>
        );
        // end::beans[]

        Assertions.assertNotNull(firstConfig);
    }
}
