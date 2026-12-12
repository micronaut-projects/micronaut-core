import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Event } from "java:io.micronaut.http.sse";
import { provided } from "micronaut";
import { Headline } from "../streaming/Headline";

// tag::class[]
@Client("/streaming/sse")
export class HeadlineClient {

    @Get({ value: "/headlines", processes: MediaType.TEXT_EVENT_STREAM })
    streamHeadlines(): AsyncIterable<Event<Headline>> {
        return provided();
    }
}
// end::class[]
