import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "ItemControllerTest" })
@MicronautTest
export class ItemControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async readsTheVariablesOfTheRoute(): Promise<void> {
        Assertions.assertEquals("Item 5, page 1", await this.get("/items/5"));
        Assertions.assertEquals("Item 5, page 3", await this.get("/items/5/3"));
    }

    @Test
    async readsTheValuesOfAListVariable(): Promise<void> {
        Assertions.assertEquals("Tags [red, green]", await this.get("/tags/red,green"));
        Assertions.assertEquals("Sum 6", await this.get("/sum/1,2,3"));
    }

    @Test
    async aValueThatDoesNotConvertIsABadRequest(): Promise<void> {
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, await this.status("/items/abc"));
    }

    @Test
    async aFilterReadsTheVariablesOfTheRoute(): Promise<void> {
        Assertions.assertEquals(HttpStatus.GONE, await this.status("/items/7"));
    }

    private async status(uri: string): Promise<HttpStatus> {
        try {
            await this.get(uri);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return HttpStatus.OK;
    }

    private async get(uri: string): Promise<string | null> {
        return await this.client.retrieve(HttpRequest.GET(uri));
    }
}
