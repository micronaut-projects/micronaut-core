import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { Body, Get, Post } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import { Person } from "./Person";

// posts the JSON a test writes, and reads the person of the response
@Client("/people")
export class PersonClient {
    @Post
    save(@Body json: string): Promise<Person> {
        return provided();
    }

    @Post("/saveReactive")
    saveReactive(@Body json: string): Promise<Person> {
        return provided();
    }

    @Post("/saveFuture")
    saveFuture(@Body json: string): Promise<Person> {
        return provided();
    }

    @Post("/saveWithArgs")
    saveWithArgs(@Body json: string): Promise<Person> {
        return provided();
    }

    @Get("/{name}")
    get(name: string): Promise<Person | null> {
        return provided();
    }
}

@Property({ name: "spec.name", value: "PersonControllerSpec" })
// The people are kept in a field of the controller, which every event loop has for itself. With the Netty server
// TypeScript runs on the loops of the server, so their number is what leaves one loop to answer.
@Property({ name: "micronaut.typescript.event-loops", value: "1" })
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class PersonControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private people!: PersonClient;

    @Test
    async testGlobalErrorHandler(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/people/error"));
            Assertions.fail("the route throws");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const error = e as HttpClientResponseException;
            Assertions.assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, error.getStatus());
            Assertions.assertEquals("Bad Things Happened: Something went wrong", error.getMessage());
        }
    }

    @Test
    async testSave(): Promise<void> {
        const json = '{"firstName":"Fred","lastName":"Flintstone","age":45}';
        let person = await this.people.save(json);
        let response = await this.client.exchange(HttpRequest.POST("/people", json));

        Assertions.assertEquals("Fred", person.firstName);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());

        person = (await this.people.get("Fred"))!;
        response = await this.client.exchange(HttpRequest.GET("/people/Fred"));

        Assertions.assertEquals("Fred", person.firstName);
        Assertions.assertEquals(HttpStatus.OK, response!.getStatus());
    }

    @Test
    async testSaveReactive(): Promise<void> {
        const json = '{"firstName":"Wilma","lastName":"Flintstone","age":36}';
        const person = await this.people.saveReactive(json);
        const response = await this.client.exchange(HttpRequest.POST("/people/saveReactive", json));

        Assertions.assertEquals("Wilma", person.firstName);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
    }

    @Test
    async testSaveFuture(): Promise<void> {
        const json = '{"firstName":"Pebbles","lastName":"Flintstone","age":0}';
        const person = await this.people.saveFuture(json);
        const response = await this.client.exchange(HttpRequest.POST("/people/saveFuture", json));

        Assertions.assertEquals("Pebbles", person.firstName);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
    }

    @Test
    async testSaveArgs(): Promise<void> {
        const json = '{"firstName":"Dino","lastName":"Flintstone","age":3}';
        const person = await this.people.saveWithArgs(json);
        const response = await this.client.exchange(HttpRequest.POST("/people/saveWithArgs", json));

        Assertions.assertEquals("Dino", person.firstName);
        Assertions.assertEquals(3, person.age);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
    }

    @Test
    async testPersonNotFound(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.GET("/people/Sally"));
            Assertions.fail("there is no Sally");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const error = e as HttpClientResponseException;
            Assertions.assertEquals("Person Not Found", error.getMessage());
            Assertions.assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        }
    }

    @Test
    async testSaveInvalidJson(): Promise<void> {
        try {
            await this.client.exchange(HttpRequest.POST("/people", '{"'));
            Assertions.fail("the body is no JSON");
        } catch (e) {
            Assertions.assertTrue(e instanceof HttpClientResponseException);
            const error = e as HttpClientResponseException;
            Assertions.assertTrue(error.getMessage()!.startsWith("Invalid JSON: Unexpected end-of-input"), error.getMessage());
            Assertions.assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        }
    }
}
