import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Event } from "java:io.micronaut.http.sse";
import { ZonedDateTime } from "java:java.time";
import { Headline } from "../streaming/Headline";

@Controller("/streaming/sse")
export class HeadlineController {

    // tag::streaming[]
    @Get({ value: "/headlines", processes: MediaType.TEXT_EVENT_STREAM }) // <1>
    async *streamHeadlines(): AsyncIterable<Event<Headline>> { // <2>
        for (let i = 0; i <= 100; i++) { // <3>
            await new Promise<void>((resolve) => setTimeout(resolve, 1000)); // <4>
            yield Event.of(new Headline("Latest Headline at " + ZonedDateTime.now()));
        }
    }
    // end::streaming[]
}
