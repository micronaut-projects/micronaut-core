import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Post } from "java:io.micronaut.http.annotation";
import { AsyncRequestBody } from "java:io.micronaut.http.body";
// end::imports[]

@Requires({ property: "spec.name", value: "PeopleControllerTest" })
// tag::class[]
@Controller("/people")
export class PeopleController {
// end::class[]

    // tag::text[]
    @Post({ uri: "/notes", consumes: MediaType.TEXT_PLAIN })
    async note(body: AsyncRequestBody): Promise<string> {
        const text = await body.text(); // <1>
        return `Received ${text.length} characters`;
    }
    // end::text[]

// tag::endclass[]
}
// end::endclass[]
