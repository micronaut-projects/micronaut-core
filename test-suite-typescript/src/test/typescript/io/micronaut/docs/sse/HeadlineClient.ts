import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Headline } from "../streaming/Headline";

// Java's client reads the events, a Publisher<Event<Headline>>. This one reads the data of each event: the data of
// an Event that a stream hands out arrives as the Java bean of Headline, and not as an object of the class.
// tag::class[]
@Client("/streaming/sse")
export class HeadlineClient {

    @Get({ value: "/headlines", processes: MediaType.TEXT_EVENT_STREAM })
    streamHeadlines(): AsyncIterable<Headline> {
        return provided();
    }
}
// end::class[]
