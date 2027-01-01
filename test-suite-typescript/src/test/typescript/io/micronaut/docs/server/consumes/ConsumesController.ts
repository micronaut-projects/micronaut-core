import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Consumes, Controller, Post } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "consumesspec" })
// tag::clazz[]
@Controller("/consumes")
export class ConsumesController {
    @Post // <1>
    index(): HttpResponse<void> {
        return HttpResponse.ok();
    }

    @Consumes([MediaType.APPLICATION_FORM_URLENCODED, MediaType.APPLICATION_JSON]) // <2>
    @Post("/multiple")
    multipleConsumes(): HttpResponse<void> {
        return HttpResponse.ok();
    }

    @Post({ value: "/member", consumes: MediaType.TEXT_PLAIN }) // <3>
    consumesMember(): HttpResponse<void> {
        return HttpResponse.ok();
    }
}
// end::clazz[]
