import { HttpRequest, MediaType } from "java:io.micronaut.http";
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
    async testEchoResponse(): Promise<void> {
        const body = "My Text";
        const response = await this.client.retrieve(
            HttpRequest.POST("/receive/echo", body)
                .contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals(body, response);
    }

    @Test
    async testEchoReactiveResponse(): Promise<void> {
        const body = "My Text";
        const response = await this.client.retrieve(
            HttpRequest.POST("/receive/echo-publisher", body)
                .contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals(body, response);
    }
}
