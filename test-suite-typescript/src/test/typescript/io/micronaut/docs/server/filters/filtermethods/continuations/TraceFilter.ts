import { TraceService } from "../TraceService";
// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { FilterContinuation } from "java:io.micronaut.http.filter";
// end::imports[]

@Requires({ property: "spec.filter", value: "TraceFilterContinuation" })
@ServerFilter("/hello/**")
export class TraceFilter {
    constructor(private readonly traceService: TraceService) { // <2>
    }

    // tag::doFilter[]
    @RequestFilter
    async filterRequest(request: HttpRequest<any>, // <4>
                        continuation: FilterContinuation<Promise<MutableHttpResponse<any>>>): Promise<MutableHttpResponse<any>> { // <1>
        this.traceService.trace(request);
        const res = await continuation.proceed(); // <2>
        res.getHeaders().add("X-Trace-Enabled", "true"); // <3>
        return res;
    }
    // end::doFilter[]
// tag::endclass[]
}
// end::endclass[]
