import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class WritableSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testRenderTemplate(): Promise<void> {
        Assertions.assertEquals("Dear Fred Flintstone. Nice to meet you.", await this.client.retrieve("/template/welcome"));
    }

    @Test
    async testTheCorrectHeadersAreApplied(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/template/welcome"));

        Assertions.assertTrue(response!.getHeaders().contains("Date"));
        Assertions.assertTrue(response!.getHeaders().contains("Content-Length"));
    }
}
