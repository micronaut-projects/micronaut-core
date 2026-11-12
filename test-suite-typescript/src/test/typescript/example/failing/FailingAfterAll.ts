import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { AfterAll, Tag, Test } from "java:org.junit.jupiter.api";

// A static method that fails after the tests of its class, to see that it runs. The build leaves the tag out;
// FailureReportingTest runs the class.
@MicronautTest
@Tag("fails")
export class FailingAfterAll {
    private static ran = 0;

    @Test
    passes(): void {
        FailingAfterAll.ran++;
    }

    @AfterAll
    static finish(): void {
        throw new Error(`thrown after ${FailingAfterAll.ran} test`);
    }
}
