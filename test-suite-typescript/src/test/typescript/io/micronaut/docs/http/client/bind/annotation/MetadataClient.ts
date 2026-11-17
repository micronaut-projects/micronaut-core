import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { Metadata } from "./Metadata";

//tag::clazz[]
@Client("/")
export class MetadataClient {

    @Get("/client/bind")
    get(@Metadata metadata: Map<string, any>): Promise<string> {
        return provided();
    }
}
//end::clazz[]
