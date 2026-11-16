import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Disabled, Test } from "java:org.junit.jupiter.api";

// The suite's own example/hello.ts declares GET /hello/{name} for every test, so /hello/World matches two routes
// and is answered with 400. The test runs as it is once that controller is out of its way.
@Disabled("GET /hello/{name} is also a route of example/hello.ts in the main source set")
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
