import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Book } from "./Book";
import { CustomError } from "./CustomError";
import { OtherError } from "./OtherError";

@Property({ name: "spec.name", value: "BindHttpClientExceptionBodySpec" })
@MicronautTest
export class BindHttpClientExceptionBodySpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async afterAnHttpClientExceptionTheResponseBodyCanBeBoundToAPOJO(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/books/1680502395"),
                Argument.of(Book),
                Argument.of(CustomError));
            Assertions.fail("the response is an error");
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            Assertions.assertEquals(HttpStatus.UNAUTHORIZED, e.getResponse().getStatus());
            const jsonError = e.getResponse().getBody(CustomError);
            Assertions.assertTrue(jsonError.isPresent());
        }
    }

    @Test
    async testExceptionBindingErrorResponse(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/books/1680502395"),
                Argument.of(Book), // <1>
                Argument.of(OtherError)); // <2>
            Assertions.fail("the response is an error");
        } catch (e) {
            if (!(e instanceof HttpClientResponseException)) {
                throw e;
            }
            Assertions.assertEquals(HttpStatus.UNAUTHORIZED, e.getResponse().getStatus());

            const jsonError = e.getResponse().getBody(OtherError);
            Assertions.assertNotNull(jsonError);
            Assertions.assertFalse(jsonError.isPresent());
        }
    }
}
