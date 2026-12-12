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

const MAX_FILE_SIZE = 512 * 1024;

@Property({ name: "spec.name", value: "ProfileControllerTest" })
@Property({ name: "micronaut.server.multipart.max-file-size", value: "524288" })
@MicronautTest
export class ProfileControllerTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async readsTheWholeForm(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("age", "30")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .build();
        Assertions.assertEquals("Fred (30) sent avatar.png of 7 bytes", await this.post("/profile/form", body));

        const withoutAge = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .build();
        Assertions.assertEquals("Fred (18) sent avatar.png of 7 bytes", await this.post("/profile/form", withoutAge));
    }

    @Test
    async aMissingFileIsABadRequest(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Fred")
            .build();
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, await this.status("/profile/form", body));
    }

    @Test
    async bindsTheFilesAndFieldsOfTheForm(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
            .addPart("documents", "letter.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("letter"))
            .build();
        Assertions.assertEquals("Fred sent avatar.png without a cover and 2 documents", await this.post("/profile/arguments", body));

        const withCover = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .addPart("cover", "cover.png", MediaType.IMAGE_PNG_TYPE, bytes("cover"))
            .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
            .build();
        Assertions.assertEquals("Fred sent avatar.png with cover.png and 1 documents", await this.post("/profile/arguments", withCover));
    }

    @Test
    async aFileLargerThanTheMaximumFileSizeIsTooLarge(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, new Array<int>(2 * MAX_FILE_SIZE).fill(0))
            .addPart("documents", "cv.pdf", MediaType.APPLICATION_PDF_TYPE, bytes("cv"))
            .build();
        Assertions.assertEquals(HttpStatus.REQUEST_ENTITY_TOO_LARGE, await this.status("/profile/arguments", body));
    }

    @Test
    async streamsAPart(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("title", "Holiday")
            .addPart("video", "holiday.mp4", MediaType.APPLICATION_OCTET_STREAM_TYPE, new Array<int>(256 * 1024).fill(0))
            .build();
        Assertions.assertEquals("Holiday stored holiday.mp4", await this.post("/profile/video", body));
    }

    @Test
    async aFieldSentAfterAStreamedPartIsABadRequest(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("video", "holiday.mp4", MediaType.APPLICATION_OCTET_STREAM_TYPE, new Array<int>(256 * 1024).fill(0))
            .addPart("title", "Holiday")
            .build();
        Assertions.assertEquals(HttpStatus.BAD_REQUEST, await this.status("/profile/video", body));
    }

    @Test
    async readsThePartsOneByOne(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("name", "Fred")
            .addPart("avatar", "avatar.png", MediaType.IMAGE_PNG_TYPE, bytes("picture"))
            .addPart("age", "30")
            .build();
        Assertions.assertEquals("name=Fred, avatar stored, age=30, ", await this.post("/profile/parts", body));
    }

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
