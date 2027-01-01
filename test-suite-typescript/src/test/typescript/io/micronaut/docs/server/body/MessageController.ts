// tag::imports[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
// end::imports[]
// tag::importsreactive[]
// end::importsreactive[]

// tag::class[]
@Controller("/receive")
export class MessageController {
// end::class[]

    // tag::echo[]
    @Post({ value: "/echo", consumes: MediaType.TEXT_PLAIN }) // <1>
    echo(@Body text: string): string { // <2>
        return text; // <3>
    }
    // end::echo[]

    // tag::echoReactive[]
    @Post({ value: "/echo-publisher", consumes: MediaType.TEXT_PLAIN }) // <1>
    async echoFlow(@Body text: AsyncIterable<string>): Promise<HttpResponse<string>> { // <2>
        let buffer = "";
        for await (const chunk of text) { // <3>
            buffer += chunk;
        }
        return HttpResponse.ok(buffer);
    }
    // end::echoReactive[]

// tag::endclass[]
}
// end::endclass[]
