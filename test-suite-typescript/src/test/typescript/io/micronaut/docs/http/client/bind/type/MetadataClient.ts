import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Metadata } from "./Metadata";

//tag::clazz[]
@Client("/")
export class MetadataClient {

    @Get("/client/bind")
    get(metadata: Metadata): Promise<string> {
        return provided();
    }
}
//end::clazz[]
