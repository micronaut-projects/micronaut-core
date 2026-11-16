import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@MicronautTest
export class UploadControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testFileUpload(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, bytes("{\"title\":\"Foo\"}"))
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    @Test
    async testFileUploadOutputStream(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, bytes("{\"title\":\"Foo\"}"))
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload/outputStream", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }
}

function bytes(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
