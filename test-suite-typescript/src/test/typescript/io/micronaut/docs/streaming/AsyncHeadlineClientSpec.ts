import { HttpRequest } from "java:io.micronaut.http";
import { AsyncStreamingHttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { AsyncHeadlineClient } from "./AsyncHeadlineClient";
import { Headline } from "./Headline";

@MicronautTest
export class AsyncHeadlineClientSpec {

    @Inject
    private headlineClient!: AsyncHeadlineClient;

    @Inject
    @Client("/")
    private client!: AsyncStreamingHttpClient;

    @Test
    async declarativeClient(): Promise<void> {
        // tag::declarative[]
        const headlines = await this.headlineClient.streamHeadlines(); // <1>
        const first = await headlines.next(); // <2>
        headlines.close(); // <3>
        // end::declarative[]

        Assertions.assertTrue(first.orElseThrow().text.startsWith("Latest Headline"));
    }

    @Test
    async asyncStreamingClient(): Promise<void> {
        // tag::async[]
        const headlines = await this.client.jsonStream(HttpRequest.GET("/streaming/headlines"), Headline); // <1>
        let first;
        try {
            first = await headlines.next(); // <2>
        } finally {
            headlines.close(); // <3>
        }
        // end::async[]

        Assertions.assertTrue(first.orElseThrow().text.startsWith("Latest Headline"));
    }
}
