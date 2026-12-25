import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { Qualifiers } from "java:io.micronaut.inject.qualifiers";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Channel } from "./Channel";

@MicronautTest
@Property({ name: "labelled-channels.sms.sender", value: "Fred" })
@Property({ name: "labelled-channels.email.sender", value: "Bob" })
export class LabelInterceptorTest {

    @Inject
    private context!: ApplicationContext;

    @Test
    testEachTargetIsLabelledWithItsQualifier(): void {
        // tag::test[]
        const sms = this.context.getBean(Channel, Qualifiers.byName("sms"));
        const email = this.context.getBean(Channel, Qualifiers.byName("email"));

        Assertions.assertEquals("[sms] Hello from Fred", sms.send("Hello"));
        Assertions.assertEquals("[email] Hello from Bob", email.send("Hello"));
        // end::test[]
    }
}
