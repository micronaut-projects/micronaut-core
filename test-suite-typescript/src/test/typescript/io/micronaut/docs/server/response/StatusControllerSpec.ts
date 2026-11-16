import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "httpstatus" })
@MicronautTest
export class StatusControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testStatus(): Promise<void> {
        let response = await this.client.exchange(HttpRequest.GET("/status"));
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());

        Assertions.assertEquals("success", await this.client.retrieve("/status"));
        Assertions.assertEquals("success", await this.client.retrieve("/status/http-response"));

        response = await this.client.exchange(HttpRequest.GET("/status/http-response"));
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());

        response = await this.client.exchange(HttpRequest.GET("/status/http-status"));
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
    }
}
