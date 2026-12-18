import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { System } from "java:java.lang";
import { Files, Path } from "java:java.nio.file";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@Property({ name: "spec.name", value: "FormRoutesTest" })
@Property({ name: "uploads.directory", value: "${java.io.tmpdir}" })
@MicronautTest
export class FormRoutesTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aUrlEncodedForm(): Promise<void> {
        const answer = await this.client.retrieve(HttpRequest.POST("/forms/signup", { name: "Ada", age: "36" })
            .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE));
        Assertions.assertEquals("Welcome Ada, 36", answer);
        const withDefault = await this.client.retrieve(HttpRequest.POST("/forms/signup", { name: "Bob" })
            .contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE));
        Assertions.assertEquals("Welcome Bob, 18", withDefault);
    }

    @Test
    async aCollectedMultipartForm(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Ada")
            .addPart("avatar", "ada.png", MediaType.IMAGE_PNG_TYPE, new Array<int>(2048).fill(0))
            .build();
        const answer = await this.client.retrieve(HttpRequest.POST("/forms/profile", body)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE));
        Assertions.assertEquals("Ada sent ada.png, 2048 bytes", answer);
    }

    @Test
    async aStreamedFilePart(): Promise<void> {
        const content = "line\n".repeat(10_000);
        const body = MultipartBody.builder()
            .addPart("file", "lines.txt", MediaType.TEXT_PLAIN_TYPE, bytes(content))
            .build();
        const response = await this.client.exchange(HttpRequest.POST("/forms/upload", body)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE), Argument.STRING);
        Assertions.assertEquals(HttpStatus.CREATED, response!.getStatus());
        const file = Path.of(System.getProperty("java.io.tmpdir"), response!.body()!);
        try {
            Assertions.assertEquals(content, Files.readString(file));
        } finally {
            Files.deleteIfExists(file);
        }
    }
}

function bytes(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
