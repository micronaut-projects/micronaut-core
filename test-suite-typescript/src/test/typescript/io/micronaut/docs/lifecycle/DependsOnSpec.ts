import { ApplicationContext } from "java:io.micronaut.context";
import { ShutdownLog } from "java:io.micronaut.docs.lifecycle";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { List } from "java:java.util";
import { MessageConsumer } from "./MessageConsumer";

@MicronautTest
export class DependsOnSpec {

    @Test
    testDependsOnOrdersCreationAndDestruction(): void {
        ShutdownLog.clear();
        const context = ApplicationContext.run();
        context.getBean(MessageConsumer);
        Assertions.assertEquals(List.of("publisher created", "consumer created"), ShutdownLog.events());
        context.stop();
        Assertions.assertEquals(List.of("publisher created", "consumer created", "consumer stopped", "publisher closed"), ShutdownLog.events());
    }
}
