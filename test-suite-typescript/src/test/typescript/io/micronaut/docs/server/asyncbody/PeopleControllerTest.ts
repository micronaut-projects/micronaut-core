import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "PeopleControllerTest" })
@Property({ name: "micronaut.server.max-request-buffer-size", value: "262144" })
@MicronautTest
export class PeopleControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theControllerReadsTheBody(): Promise<void> {
        const response = await this.client.retrieve(
            HttpRequest.POST("/messages", "Hello Fred").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("Received Hello Fred", response);
    }

    @Test
    async readsTheBodyAsText(): Promise<void> {
        const response = await this.client.retrieve(
            HttpRequest.POST("/people/notes", "Call Fred").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("Received 9 characters", response);
    }
}
