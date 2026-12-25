import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Book } from "./Book";

@MicronautTest
export class BookControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testPostWithURITemplate(): Promise<void> {
        // tag::posturitemplate[]
        const response = await this.client.exchange(
            HttpRequest.POST("/amazon/book/{title}", new Book("The Stand")),
            Book
        );
        // end::posturitemplate[]

        const message = response!.getBody(Book); // <2>
        // check the status
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus()); // <3>
        // check the body
        Assertions.assertTrue(message.isPresent());
        Assertions.assertEquals("The Stand", message.get().title);
    }

    @Test
    async testPostFormData(): Promise<void> {
        // tag::postform[]
        const response = await this.client.exchange(
            HttpRequest.POST("/amazon/book/{title}", new Book("The Stand"))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED),
            Book
        );
        // end::postform[]

        const message = response!.getBody(Book); // <2>
        // check the status
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus()); // <3>
        // check the body
        Assertions.assertTrue(message.isPresent());
        Assertions.assertEquals("The Stand", message.get().title);
    }
}
