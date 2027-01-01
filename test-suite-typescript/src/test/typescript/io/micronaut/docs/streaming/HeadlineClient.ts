// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Headline } from "./Headline";
// end::imports[]

// tag::class[]
@Client("/streaming")
export class HeadlineClient {

    @Get({ value: "/headlines", processes: MediaType.APPLICATION_JSON_STREAM }) // <1>
    streamHeadlines(): AsyncIterable<Headline> { // <2>
        return provided();
    }
// end::class[]

    @Get({ value: "/headlines", processes: MediaType.APPLICATION_JSON_STREAM }) // <1>
    streamFlux(): AsyncIterable<Headline> {
        return provided();
    }

// tag::endclass[]
}
// end::endclass[]
