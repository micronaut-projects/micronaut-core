// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { ZonedDateTime } from "java:java.time";
import { Headline } from "./Headline";
// end::imports[]

@Controller("/streaming")
export class HeadlineController {

    // tag::streaming[]
    @Get({ value: "/headlines", processes: MediaType.APPLICATION_JSON_STREAM }) // <1>
    async *streamHeadlines(): AsyncIterable<Headline> { // <2>
        for (let i = 0; i <= 100; i++) { // <3>
            await new Promise<void>((resolve) => setTimeout(resolve, 1000)); // <4>
            yield new Headline("Latest Headline at " + ZonedDateTime.now());
        }
    }
    // end::streaming[]
}
