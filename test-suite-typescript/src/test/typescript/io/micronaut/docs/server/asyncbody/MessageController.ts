import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "PeopleControllerTest" })
// tag::class[]
@Controller("/messages")
export class MessageController {
    @Post({ consumes: MediaType.TEXT_PLAIN })
    receive(@Body message: string): string { // <1>
        return "Received " + message;
    }
}
// end::class[]
