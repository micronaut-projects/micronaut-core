import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "RouteConditionControllerSpec" })
@MicronautTest
export class RouteConditionControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testRouteConditionV1(): Promise<void> {
        const response = await this.client.retrieve(HttpRequest.GET("/api/hello"));
        Assertions.assertEquals("Hello v1", response);
    }

    @Test
    async testRouteConditionV2(): Promise<void> {
        const response = await this.client.retrieve(HttpRequest.GET("/api/hello?v=2"));
        Assertions.assertEquals("Hello v2", response);
    }

    @Test
    async testRouteConditionFallsBackToV1ForUnmatchedVersion(): Promise<void> {
        const response = await this.client.retrieve(HttpRequest.GET("/api/hello?v=3"));
        Assertions.assertEquals("Hello v1", response);
    }
}
