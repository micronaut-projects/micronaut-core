import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { Argument } from "java:io.micronaut.core.type";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { bytes, int } from "micronaut";

@Property({ name: "spec.name", value: "FormControllerTest" })
@MicronautTest
export class FormControllerTest {
    @Inject
    @Client("/")
    private httpClient!: HttpClient;

    @Test
    async testString(): Promise<void> {
        Assertions.assertEquals("New user name for user ID 5: yawkat", await this.post("/form/string", MultipartBody.builder()
            .addPart("userId", "5")
            .addPart("userName", "yawkat")
            .build()));
    }

    @Test
    async testFileUpload(): Promise<void> {
        Assertions.assertEquals("Uploaded avatar for user 5: 16 bytes", await this.post("/form/file-upload", MultipartBody.builder()
            .addPart("userId", "5")
            .addPart("avatar", "avatar.png", zeros(16))
            .build()));
    }

    @Test
    async testStreamingFileUpload(): Promise<void> {
        Assertions.assertEquals("Streamed avatar for user 6: 8 bytes", await this.post("/form/file-upload-streaming", MultipartBody.builder()
            .addPart("userId", "6")
            .addPart("avatar", "avatar.png", zeros(8))
            .build()));
    }

    @Test
    async testPublisherCompletedFileUpload(): Promise<void> {
        Assertions.assertEquals("Uploaded avatar for user 7: 10 bytes", await this.post("/form/file-upload-completed-publisher", MultipartBody.builder()
            .addPart("userId", "7")
            .addPart("avatar", "a1.png", zeros(10))
            .build()));
    }

    @Test
    async testPublisherStreamingFileUpload(): Promise<void> {
        Assertions.assertEquals("Streamed avatar for user 8: 15 bytes", await this.post("/form/file-upload-streaming-publisher", MultipartBody.builder()
            .addPart("userId", "8")
            .addPart("avatar", "a1.png", zeros(15))
            .build()));
    }

    @Test
    async testPublisherPublisher(): Promise<void> {
        try {
            await this.post("/form/publisher-publisher", MultipartBody.builder()
                .addPart("userId", "8")
                .addPart("avatar", "a1.png", zeros(15))
                .addPart("avatar", "a2.png", zeros(30))
                .build());
        } catch (e) {
            Assertions.assertEquals("EXPERIMENT", (e as HttpClientResponseException).getResponse().getBody(Argument.STRING).get());
        }
    }

    @Test
    async testPublisherPartData(): Promise<void> {
        Assertions.assertEquals("Streamed avatars for user 8: 45 bytes", await this.post("/form/publisher-part-data", MultipartBody.builder()
            .addPart("userId", "8")
            .addPart("avatar", "a1.png", zeros(15))
            .addPart("avatar", "a2.png", zeros(30))
            .build()));
    }

    private post(path: string, body: MultipartBody) {
        return this.httpClient.retrieve(HttpRequest.POST(path, body).contentType(MediaType.MULTIPART_FORM_DATA));
    }
}

function zeros(length: int): bytes {
    return new Uint8Array(length);
}
