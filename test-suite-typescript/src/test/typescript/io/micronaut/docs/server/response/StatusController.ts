import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { Controller, Get, Status } from "java:io.micronaut.http.annotation";

@Requires({ property: "spec.name", value: "httpstatus" })
@Controller("/status")
export class StatusController {
    // tag::atstatus[]
    @Status(HttpStatus.CREATED)
    @Get({ produces: MediaType.TEXT_PLAIN })
    index(): string {
        return "success";
    }
    // end::atstatus[]

    // tag::httpstatus[]
    @Get("/http-status")
    httpStatus(): HttpStatus {
        return HttpStatus.CREATED;
    }
    // end::httpstatus[]

    // tag::httpresponse[]
    @Get({ value: "/http-response", produces: MediaType.TEXT_PLAIN })
    httpResponse(): HttpResponse<string> {
        return HttpResponse.status<string>(HttpStatus.CREATED).body("success");
    }
    // end::httpresponse[]
}
