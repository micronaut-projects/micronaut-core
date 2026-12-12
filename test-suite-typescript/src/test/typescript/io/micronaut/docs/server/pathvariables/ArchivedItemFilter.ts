// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, PathVariables } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "ItemControllerTest" })
// tag::class[]
@ServerFilter("/items/**") // <1>
export class ArchivedItemFilter {
    private static readonly ARCHIVED = [7];

    @RequestFilter
    archived(pathVariables: PathVariables): HttpResponse<any> | null { // <2>
        const id = pathVariables.findLong("id"); // <3>
        if (id.isPresent() && ArchivedItemFilter.ARCHIVED.includes(Number(id.getAsLong()))) {
            return HttpResponse.status(HttpStatus.GONE); // <4>
        }
        return null;
    }
}
// end::class[]
