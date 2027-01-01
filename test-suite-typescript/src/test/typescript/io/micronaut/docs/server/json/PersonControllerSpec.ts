import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MutableHttpResponse } from "java:io.micronaut.http";
import { Body, Filter, Get, Post } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { HttpServerFilter, ServerFilterChain } from "java:io.micronaut.http.filter";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Thread } from "java:java.lang";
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

// Names the event loop a request arrived on, in a header of the response. The filter has an object on every loop,
// so it runs on the loop of the connection.
@Requires({ property: "spec.name", value: "PersonControllerSpec" })
@Filter("/**")
export class ArrivalLoopFilter implements HttpServerFilter.Required {
    async *doFilter(request: HttpRequest<any>, chain: ServerFilterChain): AsyncGenerator<MutableHttpResponse<any>> {
        const loop = Thread.currentThread().getName();
        for await (const response of chain.proceed(request)) {
            response.getHeaders().add("X-Arrival-Loop", loop);
            yield response;
        }
    }
}

@Property({ name: "spec.name", value: "PersonControllerSpec" })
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

    // The controller is @OneObject: what a request leaves in its map a later request finds, whichever event loop
    // each of them arrives on. The requests are sent at once, so that the client opens a connection for each and
    // the server spreads the connections over its loops.
    @Test
    async testOneDatastoreForEveryLoop(): Promise<void> {
        const names: string[] = [];
        for (let i = 0; i < 24; i++) {
            names.push("Loop" + i);
        }
        const saved = await Promise.all(names.map((name, i) =>
            this.client.exchange(HttpRequest.POST("/people", `{"firstName":"${name}","lastName":"Flintstone","age":${i}}`), Person)));
        const read = await Promise.all(names.map(name => this.client.exchange(HttpRequest.GET("/people/" + name), Person)));

        names.forEach((name, i) => {
            Assertions.assertEquals(HttpStatus.CREATED, saved[i]!.getStatus());
            Assertions.assertEquals(HttpStatus.OK, read[i]!.getStatus());
            Assertions.assertEquals(name, read[i]!.body()!.firstName);
            Assertions.assertEquals(i, read[i]!.body()!.age);
        });
        const savedOn = saved.map(response => response!.getHeaders().get("X-Arrival-Loop"));
        const readOn = read.map(response => response!.getHeaders().get("X-Arrival-Loop"));
        const loops = new Set([...savedOn, ...readOn]);
        Assertions.assertTrue(loops.size > 1, "the requests arrived on one loop: " + [...loops].join(", "));
        Assertions.assertTrue(names.some((name, i) => savedOn[i] !== readOn[i]),
            "every person was read on the loop it was saved on: " + savedOn.join(", "));
        console.log("PersonControllerSpec: requests arrived on " + loops.size + " loops: " + [...loops].sort().join(", "));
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
