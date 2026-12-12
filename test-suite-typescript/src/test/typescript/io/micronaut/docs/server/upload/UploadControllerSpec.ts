import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpClientResponseException } from "java:io.micronaut.http.client.exceptions";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class UploadControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testFileUpload(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode("{\"title\":\"Foo\"}"))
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
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode("{\"title\":\"Foo\"}"))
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

    @Test
    async testCompletedFileUpload(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode("{\"title\":\"Foo\"}"))
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload/completed", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    @Test
    async testCompletedFileUploadWithFilenameButNoBytes(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode(""))
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload/completed", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    @Test
    async testCompletedFileUploadNoNameWithBytes(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode("{\"title\":\"Foo\"}"))
            .build();

        const message = await this.errorMessage("/upload/completed", body);

        Assertions.assertEquals("Field [file] was expected to be a file upload, but is missing a file name", message);
    }

    @Test
    async testCompletedFileUploadWithNoFileNameAndNoBytes(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode(""))
            .build();

        const message = await this.errorMessage("/upload/completed", body);

        // a part without a filename is an attribute, which cannot be bound to CompletedFileUpload
        Assertions.assertEquals("Field [file] was expected to be a file upload, but is missing a file name", message);
    }

    @Test
    async testCompletedFileUploadWithNoPart(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("filex", "", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode(""))
            .build();

        const message = await this.errorMessage("/upload/completed", body);

        Assertions.assertEquals("Required argument [CompletedFileUpload file] not specified", message);
    }

    @Test
    async testWholeBodyUpload(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("title", "bar")
            .addPart("file", "file.json", MediaType.APPLICATION_JSON_TYPE, new TextEncoder().encode("{\"title\":\"Foo\"}"))
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload/whole-body", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    @Test
    async testFileBytesUpload(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("file", "file.json", MediaType.TEXT_PLAIN_TYPE, new TextEncoder().encode("some data"))
            .addPart("fileName", "bar")
            .build();

        const response = await this.client.exchange(
            HttpRequest.POST("/upload/bytes", body)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );

        Assertions.assertEquals(HttpStatus.OK.getCode(), response!.code());
        Assertions.assertEquals("Uploaded", response!.getBody().get());
    }

    private async errorMessage(uri: string, body: MultipartBody): Promise<string> {
        try {
            await this.client.exchange(
                HttpRequest.POST(uri, body)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .accept(MediaType.TEXT_PLAIN_TYPE),
                JavaString
            );
        } catch (e) {
            if (e instanceof HttpClientResponseException) {
                const error = JSON.parse(e.getResponse().getBody(Argument.STRING).get());
                return error._embedded.errors[0].message;
            }
            throw e;
        }
        return Assertions.fail(`expected an error response from ${uri}`);
    }
}
