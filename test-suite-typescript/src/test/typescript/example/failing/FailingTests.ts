import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Tag, Test } from "java:org.junit.jupiter.api";

// Tests that fail, to see what JUnit is told. The build leaves the tag out; FailureReportingTest runs the class.
@MicronautTest
@Tag("fails")
export class FailingTests {
    @Test
    wrongValue(): void {
        Assertions.assertEquals("one", "two");
    }

    @Test
    async throwsLater(): Promise<void> {
        await Promise.resolve();
        throw new Error("thrown by the test");
    }

    @Test
    passes(): void {
        Assertions.assertEquals(3, 1 + 2);
    }
}
