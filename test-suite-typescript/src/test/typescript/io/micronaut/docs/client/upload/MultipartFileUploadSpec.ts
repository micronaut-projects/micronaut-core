// tag::imports[]
import { HttpRequest, HttpResponse, MediaType } from "java:io.micronaut.http";
import { Post } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { File, FileWriter } from "java:java.io";
import { String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import type { int } from "micronaut";
// end::imports[]

// tag::multipartBodyImports[]
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
// end::multipartBodyImports[]

// tag::controllerImports[]
import { Controller } from "java:io.micronaut.http.annotation";
// end::controllerImports[]

// tag::class[]
@MicronautTest
export class MultipartFileUploadSpec {
// end::class[]

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testMultipartFileRequestByteArray(): Promise<void> {
        // tag::file[]
        const toWrite = "test file";
        const file = File.createTempFile("data", ".txt");
        const writer = new FileWriter(file);
        writer.write(toWrite);
        writer.close();
        // end::file[]

        // tag::multipartBody[]
        const requestBody = MultipartBody.builder()     // <1>
            .addPart(                                   // <2>
                "data",
                file.getName(),
                MediaType.TEXT_PLAIN_TYPE,
                file
            ).build();                                  // <3>

        // end::multipartBody[]

        const response = await this.client.exchange(
            // tag::request[]
            HttpRequest.POST("/multipart/upload", requestBody)    // <1>
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE) // <2>
            // end::request[]
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );
        const body = response!.getBody().get();

        Assertions.assertEquals("Uploaded 9 bytes", body);
    }

    @Test
    async testMultipartFileRequestByteArrayWithContentType(): Promise<void> {
        // tag::multipartBodyBytes[]
        const requestBody = MultipartBody.builder()
            .addPart("data", "sample.txt", MediaType.TEXT_PLAIN_TYPE, bytes("test content"))
            .build();
        // end::multipartBodyBytes[]

        const response = await this.client.exchange(
            HttpRequest.POST("/multipart/upload", requestBody)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );
        const body = response!.getBody().get();

        Assertions.assertEquals("Uploaded 12 bytes", body);
    }

    @Test
    async testMultipartFileRequestByteArrayWithoutContentType(): Promise<void> {
        const toWrite = "test file";
        const file = File.createTempFile("data", ".txt");
        const writer = new FileWriter(file);
        writer.write(toWrite);
        writer.close();
        file.createNewFile();

        const response = await this.client.exchange(
            HttpRequest.POST("/multipart/upload", MultipartBody.builder().addPart("data", file.getName(), file))
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .accept(MediaType.TEXT_PLAIN_TYPE),
            JavaString
        );
        const body = response!.getBody().get();

        Assertions.assertEquals("Uploaded 9 bytes", body);
    }
}

@Controller("/multipart")
export class MultipartController {

    @Post({ value: "/upload", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN })
    upload(data: CompletedFileUpload): HttpResponse<string> {
        return HttpResponse.ok("Uploaded " + data.getSize() + " bytes");
    }
}

function bytes(text: string): int[] {
    return Array.from(text, character => character.charCodeAt(0));
}
