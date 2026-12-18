// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Event } from "java:io.micronaut.http.sse";
import { Headline } from "./Headline";
// end::imports[]

// tag::class[]
@Controller("/headlines")
export class HeadlineController {
    @Get({ produces: MediaType.TEXT_EVENT_STREAM })
    async *index(): AsyncIterable<Event<Headline>> { // <1>
        const versions = ["1.0", "2.0"]; // <2>
        for (const version of versions) { // <3>
            yield Event.of( // <4>
                new Headline(`Micronaut ${version} Released`, "Come and get it")
            );
        }
    } // <5>
}
// end::class[]
