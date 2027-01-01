import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { V8Engine } from "./V8Engine";

@MicronautTest
export class EngineSpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testEngine(): void {
        const engine = this.context.getBean(V8Engine);
        Assertions.assertEquals(
            8,
            engine.getCylinders()
        );
    }
}
