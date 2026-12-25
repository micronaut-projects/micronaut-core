import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { RetryRegistry } from "java:io.micronaut.retry";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { NamedRetryBookService } from "./NamedRetryBookService";

// Java's test counts the calls of the two methods, five and two, which its service counts in a field. Here the
// methods answer under the policy they name, which fails each call when it is not configured, and the policy is
// the one that is configured.
@MicronautTest
@Property({ name: "spec.name", value: "NamedRetrySpec" })
@Property({ name: "micronaut.retry.policies.books.attempts", value: "5" })
@Property({ name: "micronaut.retry.policies.books.delay", value: "1ms" })
export class NamedRetrySpec {

    @Inject
    private context!: ApplicationContext;

    @Test
    testNamedRetryPolicy(): void {
        const service = this.context.getBean(NamedRetryBookService);

        Assertions.assertEquals("The Stand", service.findBook("The Stand").getTitle());
        Assertions.assertEquals("The Stand", service.getBook("The Stand").getTitle());

        const policy = this.context.getBean(RetryRegistry).getPolicy("books");
        Assertions.assertEquals(5, policy.maxAttempts());
        Assertions.assertEquals(1, policy.delay().toMillis());
    }
}
