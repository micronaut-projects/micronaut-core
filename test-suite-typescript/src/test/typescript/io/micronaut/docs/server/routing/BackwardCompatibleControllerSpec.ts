import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "BackwardCompatibleControllerSpec" })
@MicronautTest
export class BackwardCompatibleControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testHelloWorldResponse(): Promise<void> {
        let response = await this.client.retrieve(HttpRequest.GET("/hello/World"));
        Assertions.assertEquals("Hello, World", response);

        response = await this.client.retrieve(HttpRequest.GET("/hello/person/John"));
        Assertions.assertEquals("Hello, John", response);
    }
}
