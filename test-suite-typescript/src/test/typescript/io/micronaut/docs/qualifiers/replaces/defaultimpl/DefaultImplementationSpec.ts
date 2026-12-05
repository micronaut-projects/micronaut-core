import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { CustomResponseStrategy } from "./CustomResponseStrategy";
import { ResponseStrategy } from "./ResponseStrategy";

@MicronautTest
export class DefaultImplementationSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testTheDefaultIsReplaced(): void {
        Assertions.assertTrue(this.context.getBean(ResponseStrategy) instanceof CustomResponseStrategy);
        Assertions.assertEquals(1, this.context.getBeansOfType(ResponseStrategy).size());
    }
}
