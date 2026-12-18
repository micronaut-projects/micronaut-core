import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Body, Post } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import { Person } from "./Person";

const BUFFER_LIMIT = 256 * 1024;

// posts the JSON a test writes, and reads the person of the response
@Client("/people")
export class PeopleClient {
    @Post
    save(@Body json: string): Promise<Person> {
        return provided();
    }
}

@Property({ name: "spec.name", value: "PeopleControllerTest" })
@Property({ name: "micronaut.server.max-request-buffer-size", value: "262144" })
@MicronautTest
export class PeopleControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private people!: PeopleClient;

    private async statusOf(request: HttpRequest<string>): Promise<HttpStatus> {
        try {
            await this.client.exchange(request);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return Assertions.fail("the request is refused");
    }

    @Test
    async decodesTheBody(): Promise<void> {
        const json = '{"name":"Fred","age":45}';
        const response = await this.client.exchange(
            HttpRequest.POST("/people", json).contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());

        const person = await this.people.save(json);
        Assertions.assertEquals("Fred", person.name);
        Assertions.assertEquals(45, person.age);
    }

    @Test
    async aMalformedBodyIsABadRequest(): Promise<void> {
        const status = await this.statusOf(
            HttpRequest.POST("/people", '{"name":').contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, status);
    }

    @Test
    async aBodyLargerThanTheBufferLimitIsTooLarge(): Promise<void> {
        const json = '{"name":"' + "x".repeat(4 * BUFFER_LIMIT) + '","age":45}';
        const status = await this.statusOf(
            HttpRequest.POST("/people", json).contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, status);
    }

    @Test
    async importsTheElementsOfAJsonArray(): Promise<void> {
        const elements: string[] = [];
        for (let i = 0; i < 2000; i++) {
            elements.push('{"name":"' + "x".repeat(1000) + i + '","age":' + i + "}");
        }
        const array = "[" + elements.join(",") + "]";
        // the limit applies to each element, not to the whole body
        Assertions.assertTrue(array.length > 4 * BUFFER_LIMIT);
        const response = await this.client.retrieve(
            HttpRequest.POST("/people/import", array).contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals("Imported 2000", response);
    }

    @Test
    async importsTheElementsOfAJsonStream(): Promise<void> {
        const stream = '{"name":"Fred","age":45}\n{"name":"Wilma","age":40}\n';
        const response = await this.client.retrieve(
            HttpRequest.POST("/people/import", stream).contentType(MediaType.APPLICATION_JSON_STREAM_TYPE));
        Assertions.assertEquals("Imported 2", response);
    }

    @Test
    async aFilterReadsACopyAndTheControllerReadsTheBody(): Promise<void> {
        const response = await this.client.retrieve(
            HttpRequest.POST("/messages", "Hello Fred").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("Received Hello Fred", response);
        const status = await this.statusOf(
            HttpRequest.POST("/messages", "Buy spam").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, status);
    }

    @Test
    async readsTheBodyAsText(): Promise<void> {
        const response = await this.client.retrieve(
            HttpRequest.POST("/people/notes", "Call Fred").contentType(MediaType.TEXT_PLAIN_TYPE));
        Assertions.assertEquals("Received 9 characters", response);
    }
}
