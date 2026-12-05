import { ApplicationContext } from "java:io.micronaut.context";
import { RefreshEvent } from "java:io.micronaut.runtime.context.scope.refresh";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Greeter } from "./Greeter";

@MicronautTest
export class AuditInterceptorSpec {

    @Test
    testEachTargetHasItsOwnInterceptor(): void {
        const context = ApplicationContext.run();
        try {
            // tag::test[]
            const greeter = context.getBean(Greeter);

            Assertions.assertEquals("Hello Fred (call 1)", greeter.greet("Fred")); // <1>
            Assertions.assertEquals("Goodbye Fred (call 2)", greeter.farewell("Fred"));

            context.publishEvent(new RefreshEvent()); // <2>

            Assertions.assertEquals("Hello Bob (call 1)", greeter.greet("Bob")); // <3>
            Assertions.assertEquals("Goodbye Bob (call 2)", greeter.farewell("Bob"));
            // end::test[]
        } finally {
            context.close();
        }
    }
}
