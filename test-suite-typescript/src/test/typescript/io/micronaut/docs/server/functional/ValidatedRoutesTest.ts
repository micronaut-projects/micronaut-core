import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@Property({ name: "spec.name", value: "ValidatedRoutesTest" })
export class ValidatedRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theBeanMethodValidatesTheBody(): Promise<void> {
        const created = await this.client.exchange(HttpRequest.POST("/products", { name: "lamp" }));
        Assertions.assertEquals(HttpStatus.CREATED, created!.getStatus());
        let status: HttpStatus;
        try {
            status = (await this.client.exchange(HttpRequest.POST("/products", { name: "" })))!.getStatus();
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            status = (e as HttpClientResponseException).getStatus();
        }
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, status);
    }
}
