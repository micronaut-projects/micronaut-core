import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "producesspec" })
@MicronautTest
export class ProducesControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testContentTypes(): Promise<void> {
        let response = await this.client.exchange(HttpRequest.GET("/produces"));
        Assertions.assertEquals(MediaType.APPLICATION_JSON_TYPE, response!.getContentType().get());

        response = await this.client.exchange(HttpRequest.GET("/produces/html"));
        Assertions.assertEquals(MediaType.TEXT_HTML_TYPE, response!.getContentType().get());

        response = await this.client.exchange(HttpRequest.GET("/produces/xml"));
        Assertions.assertEquals(MediaType.TEXT_XML_TYPE, response!.getContentType().get());
    }
}
