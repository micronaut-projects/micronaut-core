// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
// end::imports[]

// tag::class[]
@Client("/hello") // <1>
export class HelloClient {
    @Get({ consumes: MediaType.TEXT_PLAIN }) // <2>
    hello(): Promise<string> { // <3>
        return provided();
    }
}
// end::class[]
