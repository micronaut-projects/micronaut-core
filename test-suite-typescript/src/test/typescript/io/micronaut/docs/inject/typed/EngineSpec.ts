import { BeanContext } from "java:io.micronaut.context";
import { NoSuchBeanException } from "java:io.micronaut.context.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Engine } from "./Engine";
import { V8Engine } from "./V8Engine";

// tag::class[]
@MicronautTest
export class EngineSpec {
    @Inject
    private beanContext!: BeanContext;

    @Test
    testEngine(): void {
        Assertions.assertThrows(NoSuchBeanException, () =>
            this.beanContext.getBean(V8Engine) // <1>
        );
        const engine = this.beanContext.getBean(Engine); // <2>
        Assertions.assertEquals("Starting V8", engine.start());
    }
}
// end::class[]
