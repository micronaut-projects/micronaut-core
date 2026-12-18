import { Property } from "java:io.micronaut.context.annotation";
import { HttpHeaders, HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "PointControllerTest" })
@MicronautTest
export class PointControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testJsonWithNoAtBodyEndpoint(): Promise<void> {
        const httpRequest = HttpRequest
            .POST("/point/no-body-json", '{"x":10,"y":20}')
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON);
        const response = await this.client.retrieve(httpRequest);
        this.assertResult(response);
    }

    @Test
    async testFormWithNoAtBodyEndpoint(): Promise<void> {
        const httpRequest = HttpRequest
            .POST("/point/no-body-form", "x=10&y=20")
            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED);
        const response = await this.client.retrieve(httpRequest);
        this.assertResult(response);
    }

    private assertResult(body: string | null): void {
        Assertions.assertNotNull(body);
        const p: { x: number; y: number } = JSON.parse(body!);
        Assertions.assertEquals(10, p.x);
        Assertions.assertEquals(20, p.y);
    }
}
