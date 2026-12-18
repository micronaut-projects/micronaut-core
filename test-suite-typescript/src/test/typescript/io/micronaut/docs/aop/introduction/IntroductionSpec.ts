import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { StubExample } from "./StubExample";

@MicronautTest
export class IntroductionSpec {
    @Inject
    private applicationContext!: ApplicationContext;

    @Test
    testStubIntroduction(): void {
        // tag::test[]
        const stubExample = this.applicationContext.getBean(StubExample);

        Assertions.assertEquals(10, stubExample.getNumber());
        Assertions.assertNull(stubExample.getDate());
        // end::test[]
    }
}
