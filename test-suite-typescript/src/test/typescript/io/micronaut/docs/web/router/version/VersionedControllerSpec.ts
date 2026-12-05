import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "VersionedControllerSpec" })
@Property({ name: "micronaut.router.versioning.enabled", value: "true" })
@Property({ name: "micronaut.router.versioning.header.enabled", value: "true" })
@MicronautTest
export class VersionedControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testHeaderVersioning(): Promise<void> {
        Assertions.assertEquals("helloV1", await this.client.retrieve(HttpRequest.GET("/versioned/hello").header("X-API-VERSION", "1")));

        Assertions.assertEquals("helloV2", await this.client.retrieve(HttpRequest.GET("/versioned/hello").header("X-API-VERSION", "2")));
    }
}
