import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { PersonController } from "./PersonController";

@Property({ name: "spec.name", value: "PersonControllerFormTest" })
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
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
