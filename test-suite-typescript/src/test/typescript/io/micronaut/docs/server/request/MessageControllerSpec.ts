import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class MessageControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testIssue(): Promise<void> {
        let body = await this.client.retrieve("/request/hello?name=John");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Hello John!!", body);

        body = await this.client.retrieve("/request/hello-static?name=John");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Hello John!!", body);

        body = await this.client.retrieve("/request/hello-reactor?name=John");

        Assertions.assertNotNull(body);
        Assertions.assertEquals("Hello John!!", body);
    }
}
