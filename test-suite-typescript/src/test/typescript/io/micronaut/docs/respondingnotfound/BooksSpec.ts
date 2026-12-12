import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "respondingnotfound" })
@MicronautTest
export class BooksSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async returningNullReturns404(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/books/stock/XXXXX"));
            Assertions.fail("there is no stock");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.NOT_FOUND, (e as HttpClientResponseException).getResponse().getStatus());
        }
    }

    @Test
    async returningAPromiseOfNullReturns404(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/books/maybestock/XXXXX"));
            Assertions.fail("there is no stock");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            Assertions.assertEquals(HttpStatus.NOT_FOUND, (e as HttpClientResponseException).getResponse().getStatus());
        }
    }
}
