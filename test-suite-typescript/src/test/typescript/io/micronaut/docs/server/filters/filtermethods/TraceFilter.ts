import { TraceService } from "./TraceService";
// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { RequestFilter, ResponseFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
// end::imports[]

@Requires({ property: "spec.filter", value: "TraceFilterMethods" })
// tag::clazz[]
@ServerFilter("/hello/**") // <1>
export class TraceFilter {
    constructor(private readonly traceService: TraceService) { // <2>
    }

    @RequestFilter
    @ExecuteOn(TaskExecutors.BLOCKING) // <3>
    filterRequest(request: HttpRequest<any>): void {
        this.traceService.trace(request); // <4>
    }

    @ResponseFilter // <5>
    filterResponse(res: MutableHttpResponse<any>): void {
        res.getHeaders().add("X-Trace-Enabled", "true");
    }
}
// end::clazz[]
