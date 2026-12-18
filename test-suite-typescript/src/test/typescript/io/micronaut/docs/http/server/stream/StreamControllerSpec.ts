import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class StreamControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aBodyIsWrittenFromAnInputStream(): Promise<void> {
        Assertions.assertEquals("test", await this.client.retrieve(HttpRequest.GET("/stream/write")));
    }

    @Test
    async aBodyIsReadAsAnInputStream(): Promise<void> {
        Assertions.assertEquals("hello", await this.client.retrieve(
            HttpRequest.POST("/stream/read", "hello").contentType(MediaType.TEXT_PLAIN_TYPE)));
    }
}
