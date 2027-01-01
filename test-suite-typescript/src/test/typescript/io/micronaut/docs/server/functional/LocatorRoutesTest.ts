import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "LocatorRoutesTest" })
@MicronautTest
export class LocatorRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async theRoutesOfTheLocatedTargetAnswer(): Promise<void> {
        for (const prefix of ["/shops", "/remote-shops"]) {
            Assertions.assertEquals("north", await this.client.retrieve(HttpRequest.GET(prefix + "/north")));
            Assertions.assertEquals("coffee", await this.client.retrieve(HttpRequest.GET(prefix + "/north/items/1")));
            Assertions.assertEquals("juice", await this.client.retrieve(HttpRequest.GET(prefix + "/south/items/0")));
            Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.status(HttpRequest.GET(prefix + "/west/items/0")));
            Assertions.assertEquals(HttpStatus.METHOD_NOT_ALLOWED, await this.status(HttpRequest.DELETE(prefix + "/north/items/0")));
        }
        // the routes the function chose for the located shop
        Assertions.assertEquals("coffee", await this.client.retrieve(HttpRequest.GET("/archived-shops/north/items/1")));
        Assertions.assertEquals("juice", await this.client.retrieve(HttpRequest.GET("/archived-shops/south/item")));
        Assertions.assertEquals(HttpStatus.NOT_FOUND, await this.status(HttpRequest.GET("/archived-shops/south/items/0")));
    }

    private async status(request: HttpRequest<any>): Promise<HttpStatus> {
        try {
            await this.client.retrieve(request);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return Assertions.fail("the request did not fail");
    }
}
