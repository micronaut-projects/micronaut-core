import { Requires } from "java:io.micronaut.context.annotation";
//tag::imports[]
import { HttpResponse } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { Validated } from "java:io.micronaut.validation";
import { Valid } from "java:jakarta.validation";
import { Email } from "./Email";
//end::imports[]

@Requires({ property: "spec.name", value: "datavalidationpogo" })
//tag::clazz[]
@Validated // <1>
@Controller("/email")
export class EmailController {
    @Post("/send")
    send(@Body @Valid email: Email): HttpResponse<Record<string, string>> { // <2>
        return HttpResponse.ok({ msg: "OK" });
    }
}
//end::clazz[]
