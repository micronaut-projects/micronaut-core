import { Property } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { StreamingHttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "AsyncEventStreamSpec" })
@MicronautTest
export class AsyncEventStreamSpec {

    @Inject
    @Client("/")
    private httpClient!: StreamingHttpClient;

    @Test
    async readEventsAsTheyArrive(): Promise<void> {
        // tag::async[]
        const client = this.httpClient.toAsyncStreaming(); // <1>
        const request = HttpRequest.POST("/mcp", "{\"method\":\"ping\"}")
            .contentType(MediaType.APPLICATION_JSON_TYPE)
            .accept(MediaType.APPLICATION_JSON_TYPE, MediaType.TEXT_EVENT_STREAM_TYPE);
        const messages: (string | null)[] = [];

        const response = await client.exchangeEventStream(request, Argument.STRING); // <2>
        await response.body()! // <3>
            .forEach(async (event) => { // <4>
                messages.push(event.getData());
            });
        const sessionId = response.getHeaders().get("Mcp-Session-Id"); // <5>
        // end::async[]

        Assertions.assertEquals("abc-123", sessionId);
        Assertions.assertEquals(2, messages.length);
        Assertions.assertEquals("progress", messages[0]);
        Assertions.assertEquals("done", messages[1]);
    }
}
