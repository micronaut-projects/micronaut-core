import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType, MutableHttpResponse } from "java:io.micronaut.http";
import { Filter } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpServerFilter, ServerFilterChain } from "java:io.micronaut.http.filter";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Thread } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PersonController } from "./PersonController";

// Names the event loop a request arrived on, in a header of the response. The filter has an object on every loop,
// so it runs on the loop of the connection.
@Requires({ property: "spec.name", value: "PersonControllerFormTest" })
@Filter("/**")
export class FormArrivalLoopFilter implements HttpServerFilter.Required {
    async *doFilter(request: HttpRequest<any>, chain: ServerFilterChain): AsyncGenerator<MutableHttpResponse<any>> {
        const loop = Thread.currentThread().getName();
        for await (const response of chain.proceed(request)) {
            response.getHeaders().add("X-Arrival-Loop", loop);
            yield response;
        }
    }
}

@Property({ name: "spec.name", value: "PersonControllerFormTest" })
@MicronautTest
export class PersonControllerTest {
    @Inject
    @Client("/")
    private httpClient!: HttpClient;

    @Inject
    private controller!: PersonController;

    @Test
    async testSave(): Promise<void> {
        const payload = "firstName=Fred&lastName=Flintstone&age=45";
        const request = HttpRequest.POST("/people", payload).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE);
        await this.invoke(request);
    }

    @Test
    async saveWithArgsOptional(): Promise<void> {
        const payload = "firstName=Fred&lastName=Flintstone&age=45";
        const request = HttpRequest.POST("/people/saveWithArgsOptional", payload).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE);
        await this.invoke(request);
    }

    @Test
    async testSaveWithArgs(): Promise<void> {
        const payload = "firstName=Fred&lastName=Flintstone&age=45";
        const request = HttpRequest.POST("/people/saveWithArgs", payload).contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE);
        await this.invoke(request);
    }

    // The controller is @OneObject: the requests, sent at once so that the server spreads their connections over its
    // event loops, all fill the one map the test reads
    @Test
    async testOneDatastoreForEveryLoop(): Promise<void> {
        const names: string[] = [];
        for (let i = 0; i < 24; i++) {
            names.push("Loop" + i);
        }
        const responses = await Promise.all(names.map((name, i) => this.httpClient.exchange(
            HttpRequest.POST(i % 2 === 0 ? "/people" : "/people/saveWithArgs", `firstName=${name}&lastName=Flintstone&age=${i}`)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE))));
        const loops = new Set(responses.map(response => response!.getHeaders().get("X-Arrival-Loop")));
        Assertions.assertTrue(loops.size > 1, "the requests arrived on one loop: " + [...loops].join(", "));
        names.forEach((name, i) => {
            const person = this.controller.inMemoryDatastore.get(name);
            Assertions.assertNotNull(person, name);
            Assertions.assertEquals(i, person!.age);
        });
        Assertions.assertEquals(24, this.controller.inMemoryDatastore.size);
        console.log("PersonControllerTest: requests arrived on " + loops.size + " loops: " + [...loops].sort().join(", "));
        this.controller.inMemoryDatastore.clear();
    }

    private async invoke(request: HttpRequest<any>): Promise<void> {
        await this.httpClient.exchange(request);
        const person = this.controller.inMemoryDatastore.get("Fred");
        Assertions.assertNotNull(person);
        Assertions.assertEquals("Fred", person!.firstName);
        Assertions.assertEquals("Flintstone", person!.lastName);
        Assertions.assertEquals(45, person!.age);
        this.controller.inMemoryDatastore.clear();
    }
}
