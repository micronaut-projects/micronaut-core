import { Property } from "java:io.micronaut.context.annotation";
import { Value } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { AfterEach, Assertions, BeforeEach, Test } from "java:org.junit.jupiter.api";

// The object of a test is one JavaScript object: what a method that runs before a test leaves in a field, the test
// finds there.
export abstract class RecordingTest {
    protected readonly calls: string[] = [];

    @BeforeEach
    prepare(): void {
        this.calls.push("prepare");
    }

    @AfterEach
    async cleanUp(): Promise<void> {
        await Promise.resolve();
        this.calls.length = 0;
    }
}

@MicronautTest
@Property({ name: "lifecycle.greeting", value: "configured by the test" })
export class LifecycleTest extends RecordingTest {
    constructor(@Value("${lifecycle.greeting}") private readonly greeting: string) {
        super();
    }

    @Test
    runsAfterPrepare(): void {
        Assertions.assertEquals(1, this.calls.length);
        Assertions.assertEquals("prepare", this.calls[0]);
    }

    @Test
    async seesThePropertyOfTheTest(): Promise<void> {
        await Promise.resolve();
        Assertions.assertEquals("configured by the test", this.greeting);
    }
}
