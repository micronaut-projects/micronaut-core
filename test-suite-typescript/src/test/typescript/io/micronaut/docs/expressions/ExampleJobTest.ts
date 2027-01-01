import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ExampleJob } from "./ExampleJob";

function sleep(millis: number): Promise<void> {
    return new Promise(resolve => setTimeout(resolve, millis));
}

@Property({ name: "spec.name", value: "ExampleJobTest" })
@MicronautTest
export class ExampleJobTest {
    @Inject
    private exampleJob!: ExampleJob;

    @Test
    async testJobCondition(): Promise<void> {
        Assertions.assertTrue(this.exampleJob.isPaused());
        Assertions.assertFalse(this.exampleJob.hasJobRun());
        await sleep(5000);
        Assertions.assertFalse(this.exampleJob.hasJobRun());
        this.exampleJob.unpause();
        const deadline = Date.now() + 3000;
        while (!this.exampleJob.hasJobRun() && Date.now() < deadline) {
            await sleep(100);
        }
        Assertions.assertTrue(this.exampleJob.hasJobRun());
    }
}
