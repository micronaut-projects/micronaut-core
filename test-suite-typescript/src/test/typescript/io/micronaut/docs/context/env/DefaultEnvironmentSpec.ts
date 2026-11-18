import { ApplicationContext } from "java:io.micronaut.context";
import { Environment } from "java:io.micronaut.context.env";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Collections } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class DefaultEnvironmentSpec {

    // tag::disableEnvDeduction[]
    @Test
    testDisableEnvironmentDeductionViaBuilder(): void {
        const ctx = ApplicationContext.builder()
            .deduceEnvironment(false)
            .properties(Collections.singletonMap("micronaut.server.port", -1))
            .start();
        Assertions.assertFalse(ctx.getEnvironment().getActiveNames().contains(Environment.TEST));
        ctx.close();
    }
    // end::disableEnvDeduction[]
}
