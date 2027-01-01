import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { System } from "java:java.lang";
import { Files, Path } from "java:java.nio.file";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Item } from "./Item";

@MicronautTest
@Property({ name: "spec.name", value: "BodyRoutesTest" })
@Property({ name: "uploads.directory", value: "${java.io.tmpdir}" })
export class BodyRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aDecodedBody(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.POST("/async/items", new Item(0, "lamp")), Argument.STRING);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
        Assertions.assertEquals("lamp", JSON.parse(response!.body()!).name);
    }

    // the handlers keep the items on their event loop, where the test cannot look
    @Test
    async theElementsOfAJsonArray(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.POST("/async/items/import",
            [new Item(101, "a"), new Item(102, "b"), new Item(103, "c")]));
        Assertions.assertEquals(HttpStatus.ACCEPTED, response!.getStatus());
    }

    @Test
    async boundedText(): Promise<void> {
        Assertions.assertEquals("received 5 characters",
            await this.client.retrieve(HttpRequest.POST("/async/notes", "hello").contentType(MediaType.TEXT_PLAIN_TYPE)));
        const tooLarge = HttpRequest.POST("/async/notes", "x".repeat(2048)).contentType(MediaType.TEXT_PLAIN_TYPE);
        Assertions.assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, await this.statusOf(tooLarge));
    }

    @Test
    async aBodyWrittenToAFile(): Promise<void> {
        let content = "";
        for (let i = 0; content.length < 100_000; i++) {
            content += i;
        }
        const name = await this.client.retrieve(HttpRequest.PUT("/async/files", content).contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE));
        const file = Path.of(System.getProperty("java.io.tmpdir"), name!);
        try {
            Assertions.assertEquals(content, Files.readString(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    async aRequestRejectedWithoutReadingTheBody(): Promise<void> {
        const unauthorized = HttpRequest.POST("/async/guarded", "0123456789").contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE);
        Assertions.assertEquals(HttpStatus.UNAUTHORIZED, await this.statusOf(unauthorized));
        Assertions.assertEquals("accepted 10 bytes", await this.client.retrieve(HttpRequest.POST("/async/guarded", "0123456789")
            .contentType(MediaType.APPLICATION_OCTET_STREAM_TYPE)
            .header("X-Token", "secret")));
    }

    private async statusOf(request: HttpRequest<unknown>): Promise<HttpStatus> {
        try {
            await this.client.retrieve(request);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return Assertions.fail("the request is refused");
    }
}
