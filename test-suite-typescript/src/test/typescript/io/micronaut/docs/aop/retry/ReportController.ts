import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { Controller, Error, Get } from "java:io.micronaut.http.annotation";
import { Bulkhead, TimeLimit } from "java:io.micronaut.retry.annotation";
import { BulkheadFullException, TimeLimitExceededException } from "java:io.micronaut.retry.exception";

@Requires({ property: "spec.name", value: "ReportControllerTest" })
// tag::routes[]
@Controller("/reports")
export class ReportController {

    @Get("/busy")
    @Bulkhead({ maxConcurrent: "1" }) // <1>
    async busy(): Promise<string> {
        await new Promise<void>(resolve => setTimeout(resolve, 500));
        return "rendered";
    }

    @Get("/slow")
    @TimeLimit("100ms") // <2>
    async slow(): Promise<string> {
        await new Promise<void>(resolve => setTimeout(resolve, 2000));
        return "too late";
    }

    @Error
    full(e: BulkheadFullException): HttpResponse<string> { // <3>
        return HttpResponse.status<string>(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "1");
    }

    @Error
    late(e: TimeLimitExceededException): HttpResponse<string> { // <4>
        return HttpResponse.status<string>(HttpStatus.GATEWAY_TIMEOUT);
    }
}
// end::routes[]
