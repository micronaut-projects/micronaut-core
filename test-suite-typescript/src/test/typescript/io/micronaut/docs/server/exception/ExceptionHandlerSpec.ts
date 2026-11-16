import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "ExceptionHandlerSpec" })
@MicronautTest
export class ExceptionHandlerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testExceptionIsHandled(): Promise<void> {
        const request = HttpRequest.GET("/books/stock/1234");
        try {
            await this.client.exchange(request, Argument.LONG, Argument.STRING);
            Assertions.fail("the book is out of stock");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const response = (e as HttpClientResponseException).getResponse();
            const body = JSON.parse(response.getBody(Argument.STRING).get());

            Assertions.assertEquals(HttpStatus.BAD_REQUEST, response.status());
            Assertions.assertEquals("No stock available", body._embedded.errors[0].message);
        }
    }
}
