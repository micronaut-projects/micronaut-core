import { Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { provided } from "micronaut";
import { NameAuthorization } from "./NameAuthorization";

//tag::clazz[]
@Client("/")
export class NameAuthorizedClient {

    @Get("/client/authorized-resource")
    @NameAuthorization({ name: "Bob" }) // <1>
    get(): Promise<string> {
        return provided();
    }
}
//end::clazz[]
