import { Property } from "java:io.micronaut.context.annotation";
import { HttpHeaders, HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "contentdisposition" })
@MicronautTest
export class ContentDispositionControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testAttachmentWithFilename(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/content-disposition/report"));
        Assertions.assertEquals("attachment; filename=\"report.csv\"; filename*=utf-8''report.csv", response!.header(HttpHeaders.CONTENT_DISPOSITION));
    }

    @Test
    async testInline(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/content-disposition/preview"));
        Assertions.assertEquals("inline", response!.header(HttpHeaders.CONTENT_DISPOSITION));
    }
}
