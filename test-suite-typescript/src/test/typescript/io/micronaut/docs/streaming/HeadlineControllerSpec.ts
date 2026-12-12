import { HttpRequest } from "java:io.micronaut.http";
import { StreamingHttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Headline } from "./Headline";
import { HeadlineClient } from "./HeadlineClient";

@MicronautTest
export class HeadlineControllerSpec {

    @Inject
    @Client("/")
    private client!: StreamingHttpClient;

    // tag::streamingClient[]
    @Inject
    private headlineClient!: HeadlineClient; // <1>

    @Test
    async testClientAnnotationStreaming(): Promise<void> {
        let headline: Headline | null = null;
        for await (const next of this.headlineClient.streamHeadlines()) { // <2>
            headline = next; // <3>
            break;
        }

        Assertions.assertNotNull(headline);
        Assertions.assertTrue(headline!.text.startsWith("Latest Headline"));
    }
    // end::streamingClient[]

    @Test
    async testStreamingClient(): Promise<void> {
        // tag::streaming[]
        const headlineStream = this.client.jsonStream(
                HttpRequest.GET("/streaming/headlines"), Headline); // <1>
        let received: Headline | null = null; // <2>
        try {
            for await (const headline of headlineStream) { // <3>
                console.log("Received Headline = " + headline.text);
                received = headline; // <4>
                break;
            } // <6>
        } catch (e) { // <5>
            Assertions.fail("Asynchronous error occurred: " + e);
        }
        // end::streaming[]

        Assertions.assertNotNull(received);
        Assertions.assertTrue(received!.text.startsWith("Latest Headline"));
    }
}
