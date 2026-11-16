import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "PeopleControllerTest" })
@MicronautTest
export class MessageControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aFilterReadsACopyAndTheControllerReadsTheBody(): Promise<void> {
        const response = await this.client.retrieve(
            HttpRequest.POST("/messages", "Hello Fred").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("Received Hello Fred", response);
        try {
            await this.client.exchange(HttpRequest.POST("/messages", "Buy spam").contentType(MediaType.TEXT_PLAIN_TYPE));
            Assertions.fail("spam is refused");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.BAD_REQUEST, (e as HttpClientResponseException).getStatus());
        }
    }
}
