import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Collections } from "java:java.util";
import { Assertions, BeforeEach, Test } from "java:org.junit.jupiter.api";
import { MessageEndpoint } from "./MessageEndpoint";

// Java starts a server for each test. The tests share one here, and each starts from the message the endpoint begins with
@Property({ name: "endpoints.message.enabled", value: "true" })
@Property({ name: "spec.name", value: "MessageEndpointSpec" })
@MicronautTest
export class MessageEndpointSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private endpoint!: MessageEndpoint;

    @BeforeEach
    reset(): void {
        this.endpoint.init();
    }

    @Test
    async testReadMessageEndpoint(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/message"), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("default message", response!.body());
    }

    @Test
    async testWriteMessageEndpoint(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.POST("/message", Collections.singletonMap("newMessage", "A new message"))
            .contentType(MediaType.APPLICATION_FORM_URLENCODED), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Message updated", response!.body());
        Assertions.assertEquals(MediaType.TEXT_PLAIN_TYPE, response!.getContentType().get());

        const read = await this.client.exchange(HttpRequest.GET("/message"), JavaString);

        Assertions.assertEquals("A new message", read!.body());
    }

    @Test
    async testDeleteMessageEndpoint(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.DELETE("/message"), JavaString);

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Message deleted", response!.body());

        try {
            await this.client.exchange(HttpRequest.GET("/message"), JavaString);
            Assertions.fail("the message is deleted");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(404, (e as HttpClientResponseException).getStatus().getCode());
        }
    }
}
