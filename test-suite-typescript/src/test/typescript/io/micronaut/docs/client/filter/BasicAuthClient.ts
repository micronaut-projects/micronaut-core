//tag::class[]
import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { BasicAuth } from "./BasicAuth";

@BasicAuth // <1>
@Client("/message")
export class BasicAuthClient {

    @Get
    getMessage(): Promise<string> {
        return provided();
    }
}
//end::class[]
