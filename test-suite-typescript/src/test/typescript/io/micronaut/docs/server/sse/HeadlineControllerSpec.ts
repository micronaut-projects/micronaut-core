import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";
import { Headline } from "./Headline";

// reads the data of each event of the stream
@Client("/headlines")
export class HeadlineClient {
    @Get({ processes: MediaType.TEXT_EVENT_STREAM })
    headlines(): AsyncIterable<Headline> {
        return provided();
    }
}

@MicronautTest
export class HeadlineControllerSpec {
    @Inject
    private client!: HeadlineClient;

    @Test
    async testConsumeEventStreamObject(): Promise<void> {
        const headlines: Headline[] = [];
        for await (const headline of this.client.headlines()) {
            headlines.push(headline);
        }

        Assertions.assertEquals(2, headlines.length);
        Assertions.assertEquals("Micronaut 1.0 Released", headlines[0].title);
        Assertions.assertEquals("Come and get it", headlines[0].description);
    }
}
