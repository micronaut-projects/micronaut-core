import { Requires } from "java:io.micronaut.context.annotation";
//tag::imports[]
import { HttpResponse } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { Validated } from "java:io.micronaut.validation";
import { Valid } from "java:jakarta.validation";
import { Email } from "./Email";
import { FinalValidation } from "./FinalValidation";
//end::imports[]

@Requires({ property: "spec.name", value: "datavalidationgroups" })
//tag::clazz[]
@Validated // <1>
@Controller("/email")
export class EmailController {

    @Post("/createDraft")
    createDraft(@Body @Valid email: Email): HttpResponse<Record<string, string>> { // <2>
        return HttpResponse.ok({ msg: "OK" });
    }

    @Post("/send")
    @Validated({ groups: FinalValidation }) // <3>
    send(@Body @Valid email: Email): HttpResponse<Record<string, string>> { // <4>
        return HttpResponse.ok({ msg: "OK" });
    }
}
//end::clazz[]
