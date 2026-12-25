import { ApplicationContext } from "java:io.micronaut.context";
import { ComposedApplicationTest, QuickTest } from "java:example";
import { Assertions, TestInfo } from "java:org.junit.jupiter.api";

// What JUnit is told by annotations that carry its own
@ComposedApplicationTest
export class ComposedAnnotationTest {
    constructor(private readonly context: ApplicationContext) {
    }

    @QuickTest
    runsInTheApplicationTheAnnotationDescribes(info: TestInfo): void {
        Assertions.assertTrue(this.context.getEnvironment().getActiveNames().contains("composed"));
        Assertions.assertTrue(info.getTags().contains("application"));
        Assertions.assertTrue(info.getTags().contains("quick"));
    }

    @QuickTest
    async isWaitedFor(): Promise<void> {
        await Promise.resolve();
        Assertions.assertNotNull(this.context);
    }
}
