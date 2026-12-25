import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "HelloControllerSpec" })
@Property({ name: "spec.filter", value: "TraceFilterContinuation" })
@MicronautTest
export class TraceFilterContinuationSpec {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async testTraceFilterWithContinuations(): Promise<void> {
        const response = await this.client.exchange(HttpRequest.GET("/hello"));

        Assertions.assertEquals("true", response!.getHeaders().get("X-Trace-Enabled"));
    }
}
