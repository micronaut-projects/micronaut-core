import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "BodyLogFilterSpec" })
@MicronautTest
export class BodyLogFilterSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async simple(): Promise<void> {
        const body = '{"firstName": "Jonas", "lastName": "Konrad"}';
        const response = await this.client.exchange(HttpRequest.POST("/person", body));
        const status = response!.getStatus();

        Assertions.assertTrue(status === HttpStatus.OK || status === HttpStatus.NO_CONTENT);
    }
}
