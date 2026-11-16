import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpMethod, HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Item } from "./Item";

@MicronautTest
@Property({ name: "spec.name", value: "ItemRoutesTest" })
export class ItemRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    private async statusOf(request: HttpRequest<unknown>): Promise<HttpStatus> {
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
    async itemsAreCreatedReadAndDeleted(): Promise<void> {
        const created = await this.client.exchange(HttpRequest.POST("/items", new Item(0, "pen")), Argument.STRING);
        Assertions.assertEquals(HttpStatus.CREATED, created!.getStatus());
        const id: number = JSON.parse(created!.body()!).id;

        const item = await this.client.retrieve(HttpRequest.GET("/items/" + id), Item);
        Assertions.assertEquals(id, item!.id);
        Assertions.assertEquals("pen", item!.name);
        Assertions.assertEquals("pen", await this.client.retrieve(HttpRequest.GET("/items/" + id + "/name")));
        Assertions.assertEquals("touched " + id + " with PATCH", await this.client.retrieve(HttpRequest.PATCH("/items/" + id + "/touch", "")));
        Assertions.assertEquals("touched " + id + " with PUT", await this.client.retrieve(HttpRequest.PUT("/items/" + id + "/touch", "")));
        const count = await this.client.retrieve(HttpRequest.GET("/items/count"), Argument.INT);
        Assertions.assertTrue(count! >= 1);

        const deleted = await this.client.exchange(HttpRequest.DELETE("/items/" + id));
        Assertions.assertEquals(HttpStatus.NO_CONTENT, deleted!.getStatus());
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.statusOf(HttpRequest.GET("/items/" + id)));
    }

    // the handlers are functions of one event loop, so they share one repository, whichever loop a request arrives on
    @Test
    async theHandlersShareTheRepository(): Promise<void> {
        const calls: PromiseLike<Item | null>[] = [];
        for (let i = 0; i < 32; i++) {
            calls.push(this.client.retrieve(HttpRequest.POST("/items", new Item(0, "item " + i)), Item));
        }
        const saved = await Promise.all(calls);
        Assertions.assertEquals(32, new Set(saved.map(item => item!.id)).size);
        for (const item of saved) {
            Assertions.assertEquals(item!.name, await this.client.retrieve(HttpRequest.GET("/items/" + item!.id + "/name")));
        }
    }

    @Test
    async aCustomMethodAndANullableBody(): Promise<void> {
        Assertions.assertEquals("items: PROPFIND", await this.client.retrieve(HttpRequest.create(HttpMethod.CUSTOM, "/items", "PROPFIND")));
        const missing = await this.client.exchange(HttpRequest.POST("/items/optional", null)
            .contentType(MediaType.APPLICATION_JSON_TYPE));
        Assertions.assertEquals(HttpStatus.NO_CONTENT, missing!.getStatus());
        const present = await this.client.exchange(HttpRequest.POST("/items/optional", new Item(0, "cup")));
        Assertions.assertEquals(HttpStatus.CREATED, present!.getStatus());
    }

    @Test
    async aDecodedBodyHandledAsynchronously(): Promise<void> {
        const created = await this.client.exchange(HttpRequest.POST("/items/async", new Item(0, "mug")), Argument.STRING);
        Assertions.assertEquals(HttpStatus.CREATED, created!.getStatus());
        Assertions.assertEquals("mug", JSON.parse(created!.body()!).name);
    }

    @Test
    async anImplicitHeadRouteAndAMethodNotAllowed(): Promise<void> {
        const item = await this.client.retrieve(HttpRequest.POST("/items", new Item(0, "book")), Item);
        const head = await this.client.exchange(HttpRequest.HEAD("/items/" + item!.id));
        Assertions.assertEquals(HttpStatus.OK, head!.getStatus());
        Assertions.assertEquals(HttpStatus.METHOD_NOT_ALLOWED, await this.statusOf(HttpRequest.PATCH("/items/" + item!.id, "")));
    }
}
