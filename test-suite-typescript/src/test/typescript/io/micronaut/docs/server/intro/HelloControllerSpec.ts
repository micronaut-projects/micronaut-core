import { Property } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
// end::imports[]

@Property({ name: "spec.name", value: "HelloControllerSpec" })
// tag::class[]
@MicronautTest
export class HelloControllerSpec {
    @Inject
    private server!: EmbeddedServer; // <1>

    @Inject
    @Client("/")
    private client!: HttpClient; // <2>

    @Test
    async testHelloWorldResponse(): Promise<void> {
        const response = await this.client.retrieve("/hello"); // <3>
        Assertions.assertEquals("Hello World", response); // <4>
    }
}
// end::class[]
