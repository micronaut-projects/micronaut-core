import { BeanContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { CustomAnnotation, Example } from "./AnnotationContextExample";

@MicronautTest
export class AnnotationContextExampleTest {
    @Inject
    private beanContext!: BeanContext;

    @Test
    testAnnotationContextEvaluation(): void {
        const beanDefinition = this.beanContext.getBeanDefinition(Example);
        const val = beanDefinition.stringValue(CustomAnnotation).orElse(null);
        Assertions.assertEquals(val, "first valuesecond value");
    }
}
