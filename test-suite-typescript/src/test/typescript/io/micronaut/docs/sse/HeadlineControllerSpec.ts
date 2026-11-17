import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Headline } from "../streaming/Headline";
import { HeadlineClient } from "./HeadlineClient";

@MicronautTest
export class HeadlineControllerSpec {

    // tag::streamingClient[]
    @Inject
    private headlineClient!: HeadlineClient;

    @Test
    async testClientAnnotationStreaming(): Promise<void> {
        let headline: Headline | null = null;
        for await (const next of this.headlineClient.streamHeadlines()) {
            headline = next;
            break;
        }

        Assertions.assertNotNull(headline);
        Assertions.assertTrue(headline!.text.startsWith("Latest Headline"));
    }
    // end::streamingClient[]
}
