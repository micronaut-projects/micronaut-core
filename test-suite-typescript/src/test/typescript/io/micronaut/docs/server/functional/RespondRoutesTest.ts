import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "RespondRoutesTest" })
export class RespondRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theRoutesAnswerWithoutAHandler(): Promise<void> {
        const ping = await this.client.exchange(HttpRequest.GET("/ping"), JavaString);
        Assertions.assertEquals("pong", ping!.body());
        Assertions.assertEquals("max-age=60", ping!.getHeaders().get("Cache-Control"));
        // the client follows the redirect
        Assertions.assertEquals("pong", await this.client.retrieve(HttpRequest.GET("/old-ping")));
        Assertions.assertEquals("visit 1", await this.client.retrieve(HttpRequest.GET("/visits")));
        Assertions.assertEquals("visit 2", await this.client.retrieve(HttpRequest.GET("/visits")));
        Assertions.assertEquals("Hello World", await this.client.retrieve(HttpRequest.GET("/greetings/World")));
        try {
            await this.client.retrieve(HttpRequest.POST("/legacy/webhook", "{}"));
            Assertions.fail("the webhook is gone");
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            Assertions.assertEquals(HttpStatus.GONE, e.getStatus());
        }
    }
}
