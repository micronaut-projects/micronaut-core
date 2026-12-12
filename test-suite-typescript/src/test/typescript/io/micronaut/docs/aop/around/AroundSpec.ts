import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalArgumentException } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { NotNullExample } from "./NotNullExample";

@MicronautTest
export class AroundSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    // tag::test[]
    @Test
    testNotNull(): void {
        const ex = Assertions.assertThrows(IllegalArgumentException, () => {
            const exampleBean = this.applicationContext.getBean(NotNullExample);
            exampleBean.doWork(null);
        });
        Assertions.assertEquals(ex.getMessage(), "Null parameter [taskName] not allowed");
    }
    // end::test[]
}
