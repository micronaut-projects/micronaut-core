// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { BodyElements } from "java:io.micronaut.http.body";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Headline } from "./Headline";
// end::imports[]

// tag::class[]
@Client("/streaming")
export class AsyncHeadlineClient {

    @Get({ value: "/headlines", processes: MediaType.APPLICATION_JSON_STREAM })
    streamHeadlines(): Promise<BodyElements<Headline>> { // <1>
        return provided();
    }
}
// end::class[]
