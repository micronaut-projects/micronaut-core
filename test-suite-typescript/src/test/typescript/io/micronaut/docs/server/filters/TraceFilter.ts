import { TraceService } from "./TraceService";
// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest, MutableHttpResponse } from "java:io.micronaut.http";
import { Filter } from "java:io.micronaut.http.annotation";
import { HttpServerFilter, ServerFilterChain } from "java:io.micronaut.http.filter";
// end::imports[]

@Requires({ property: "spec.filter", value: "TraceFilter" })
// tag::clazz[]
@Filter("/hello/**") // <1>
export class TraceFilter implements HttpServerFilter.Required { // <2>
    constructor(private readonly traceService: TraceService) { // <3>
    }

    async *doFilter(request: HttpRequest<any>, chain: ServerFilterChain): AsyncGenerator<MutableHttpResponse<any>> {
        await this.traceService.trace(request); // <4>
        for await (const res of chain.proceed(request)) { // <5>
            res.getHeaders().add("X-Trace-Enabled", "true"); // <6>
            yield res;
        }
    }
}
// end::clazz[]
