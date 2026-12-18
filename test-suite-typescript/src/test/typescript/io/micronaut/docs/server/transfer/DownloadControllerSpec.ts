import { HttpHeaders, HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// The Java example has no test: this one says that the route sends the stream as a download.
@MicronautTest
export class DownloadControllerSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testDownloadCsv(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/download/csv"));
        Assertions.assertEquals('attachment; filename="data.csv"', response!.header(HttpHeaders.CONTENT_DISPOSITION));
        Assertions.assertEquals("data1,data2data3,data4", await this.client.retrieve("/download/csv"));
    }
}
