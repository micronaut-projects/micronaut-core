// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpHeaderEntry, HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { ResponseHeaderPopulator } from "java:io.micronaut.http.server.filter";
import { Singleton } from "java:jakarta.inject";
import { List } from "java:java.util";
import type { JavaList } from "micronaut";
// end::imports[]

@Requires({ property: "spec.filter", value: "SecurityHeaderPopulator" })
// tag::clazz[]
@Singleton // <1>
export class SecurityHeaderPopulator implements ResponseHeaderPopulator.Required {
    findHttpHeaders(request: HttpRequest<any>, response: HttpResponse<any>): JavaList<HttpHeaderEntry> { // <2>
        return List.of(new HttpHeaderEntry("X-Content-Type-Options", "nosniff")); // <3>
    }
}
// end::clazz[]
