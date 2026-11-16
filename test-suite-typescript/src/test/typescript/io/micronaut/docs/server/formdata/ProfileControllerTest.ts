import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";

@Property({ name: "spec.name", value: "ProfileControllerTest" })
@MicronautTest
export class ProfileControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aFilterReadsTheFormBeforeTheController(): Promise<void> {
        const accepted = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("terms", "true")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .build();
        Assertions.assertEquals("Welcome Fred, your avatar has 7 bytes", await this.post("/signup", accepted));

        const refused = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .build();
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, await this.status("/signup", refused));
    }

    private post(uri: string, body: MultipartBody) {
        return this.client.retrieve(HttpRequest.POST(uri, body).contentType(MediaType.MULTIPART_FORM_DATA_TYPE));
    }

    private async status(uri: string, body: MultipartBody): Promise<HttpStatus> {
        try {
            await this.post(uri, body);
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                return e.getStatus();
            }
            throw e;
        }
        return Assertions.fail(`expected an error response from ${uri}`);
    }
}

function bytes(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
