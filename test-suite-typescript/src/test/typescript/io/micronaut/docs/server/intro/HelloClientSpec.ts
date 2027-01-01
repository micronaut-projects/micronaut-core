import { Property } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { HelloClient } from "./HelloClient";
// end::imports[]

@Property({ name: "spec.name", value: "HelloControllerSpec" })
// tag::class[]
@MicronautTest // <1>
export class HelloClientSpec {
    @Inject
    private client!: HelloClient; // <2>

    @Test
    async testHelloWorldResponse(): Promise<void> {
        Assertions.assertEquals("Hello World", await this.client.hello()); // <3>
    }
}
// end::class[]
