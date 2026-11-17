import { TraceService } from "../TraceService";
// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { FilterContinuation } from "java:io.micronaut.http.filter";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
// end::imports[]

@Requires({ property: "spec.filter", value: "TraceFilterContinuation" })
@ServerFilter("/hello/**")
export class TraceFilter {
    constructor(private readonly traceService: TraceService) { // <2>
    }

    // tag::doFilter[]
    @RequestFilter
    @ExecuteOn(TaskExecutors.BLOCKING) // <4>
    filterRequest(request: HttpRequest<any>, continuation: FilterContinuation<MutableHttpResponse<any>>): void { // <1>
        this.traceService.trace(request);
        const res = continuation.proceed(); // <2>
        res.getHeaders().add("X-Trace-Enabled", "true"); // <3>
    }
    // end::doFilter[]
// tag::endclass[]
}
// end::endclass[]
