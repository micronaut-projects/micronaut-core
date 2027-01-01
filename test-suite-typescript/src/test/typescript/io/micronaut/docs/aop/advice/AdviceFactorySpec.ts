import { ApplicationContext } from "java:io.micronaut.context";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { MyBean } from "./MyBean";

@MicronautTest
export class AdviceFactorySpec {
    @Inject
    private context!: ApplicationContext;

    @Test
    testAopAdviceOnFactoryBeans(): void {
        const beans = this.context.getBeansOfType(MyBean);

        Assertions.assertEquals(2, beans.size());
        for (const bean of beans) {
            Assertions.assertTrue(bean instanceof MyBean);
            Assertions.assertEquals("Done", bean.doWork());
        }
    }
}
