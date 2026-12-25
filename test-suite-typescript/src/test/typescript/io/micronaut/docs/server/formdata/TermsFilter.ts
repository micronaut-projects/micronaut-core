import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { FormData } from "java:io.micronaut.http.form";
// end::imports[]

@Requires({ property: "spec.name", value: "ProfileControllerTest" })
// tag::class[]
@ServerFilter("/signup")
export class TermsFilter {
    @RequestFilter
    requireTerms(form: FormData): HttpResponse<any> | null { // <1>
        if (!form.getBoolean("terms", false)) { // <2>
            return HttpResponse.badRequest("The terms must be accepted");
        }
        return null; // <3>
    }
}
// end::class[]
