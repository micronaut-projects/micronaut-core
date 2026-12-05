import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { UriBuilder } from "java:io.micronaut.http.uri";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Collections, Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Message } from "./Message";

@Property({ name: "spec.name", value: "HelloControllerSpec" })
@MicronautTest
export class HelloControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testSimpleRetrieve(): Promise<void> {
        // tag::simple[]
        const uri = UriBuilder.of("/hello/{name}")
            .expand(Collections.singletonMap("name", "John"))
            .toString();
        Assertions.assertEquals("/hello/John", uri);

        const result = await this.client.retrieve(uri);

        Assertions.assertEquals("Hello John", result);
        // end::simple[]
    }

    @Test
    async testRetrieveWithHeaders(): Promise<void> {
        // tag::headers[]
        const response = await this.client.retrieve(
            HttpRequest.GET("/hello/John")
                .header("X-My-Header", "SomeValue")
        );
        // end::headers[]

        Assertions.assertEquals("Hello John", response);
    }

    @Test
    async testRetrieveWithJSON(): Promise<void> {
        // tag::jsonmap[]
        let response = await this.client.retrieve(
            HttpRequest.GET("/greet/John"), JavaMap
        );
        // end::jsonmap[]

        Assertions.assertEquals("Hello John", response!.get("text"));

        // tag::jsonmaptypes[]
        response = await this.client.retrieve(
            HttpRequest.GET("/greet/John"),
            Argument.of(JavaMap, JavaString, JavaString) // <1>
        );
        // end::jsonmaptypes[]

        Assertions.assertEquals("Hello John", response!.get("text"));
    }

    @Test
    async testRetrieveWithPOJO(): Promise<void> {
        // tag::jsonpojo[]
        const response = await this.client.retrieve(
            HttpRequest.GET("/greet/John"), Message
        );

        Assertions.assertEquals("Hello John", response!.text);
        // end::jsonpojo[]
    }

    @Test
    async testRetrieveWithPOJOResponse(): Promise<void> {
        // tag::pojoresponse[]
        const response = await this.client.exchange(
            HttpRequest.GET("/greet/John"), Message // <1>
        );

        const message = response!.getBody(Message); // <2>
        // check the status
        Assertions.assertEquals(HttpStatus.OK, response!.getStatus()); // <3>
        // check the body
        Assertions.assertTrue(message.isPresent());
        Assertions.assertEquals("Hello John", message.get().text);
        // end::pojoresponse[]
    }

    @Test
    async testPostRequestWithString(): Promise<void> {
        // tag::poststring[]
        const response = await this.client.exchange(
            HttpRequest.POST("/hello", "Hello John") // <1>
                .contentType(MediaType.TEXT_PLAIN_TYPE)
                .accept(MediaType.TEXT_PLAIN_TYPE), // <2>
            JavaString // <3>
        );
        // end::poststring[]

        const message = response!.getBody(JavaString); // <2>
        // check the status
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus()); // <3>
        // check the body
        Assertions.assertTrue(message.isPresent());
        Assertions.assertEquals("Hello John", message.get());
    }

    @Test
    async testPostRequestWithPOJO(): Promise<void> {
        // tag::postpojo[]
        const response = await this.client.exchange(
            HttpRequest.POST("/greet", new Message("Hello John")), // <1>
            Message // <2>
        );
        // end::postpojo[]

        const message = response!.getBody(Message); // <2>
        // check the status
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus()); // <3>
        // check the body
        Assertions.assertTrue(message.isPresent());
        Assertions.assertEquals("Hello John", message.get().text);
    }
}
