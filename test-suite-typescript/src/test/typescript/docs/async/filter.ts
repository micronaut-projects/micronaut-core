import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType, MutableHttpResponse } from "java:io.micronaut.http";
import { Controller, Get, RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import { FilterContinuation } from "java:io.micronaut.http.filter";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";

@Requires({ property: "spec.name", value: "AsyncTest" })
@ServerFilter("/traced/**")
export class BlockingTraceFilter {

    // tag::filter[]
    @RequestFilter
    @ExecuteOn(TaskExecutors.BLOCKING)
    filterRequest(request: HttpRequest<any>, continuation: FilterContinuation<MutableHttpResponse<any>>): void {
        const response = continuation.proceed(); // <1>
        response.getHeaders().add("X-Trace-Enabled", "true");
    }
    // end::filter[]
}

@Requires({ property: "spec.name", value: "AsyncTest" })
@Controller("/traced")
export class TracedController {
    @Get({ value: "/hello", produces: MediaType.TEXT_PLAIN })
    hello(): string {
        return "hello";
    }
}
