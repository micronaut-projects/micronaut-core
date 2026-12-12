import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { AsyncRequestBody } from "java:io.micronaut.http.body";
// end::imports[]

@Requires({ property: "spec.name", value: "PeopleControllerTest" })
// tag::class[]
@ServerFilter("/messages")
export class SpamFilter {
    @RequestFilter
    async rejectSpam(body: AsyncRequestBody): Promise<HttpResponse<unknown> | null> { // <1>
        const text = await body.copy().text(); // <2>
        return text.includes("spam")
            ? HttpResponse.badRequest("Spam is not accepted") // <3>
            : null; // <4>
    }
}
// end::class[]
