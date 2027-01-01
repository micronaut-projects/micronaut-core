import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ContextConsumer } from "./ContextConsumer";

@MicronautTest
export class ContextConsumerTest {
    @Inject
    private consumer!: ContextConsumer;

    @Test
    testContextConsumer(): void {
        Assertions.assertTrue(this.consumer.randomField > 0 && this.consumer.randomField < 20);
    }
}
