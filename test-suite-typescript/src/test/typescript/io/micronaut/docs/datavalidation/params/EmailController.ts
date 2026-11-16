import { Requires } from "java:io.micronaut.context.annotation";
//tag::imports[]
import { HttpResponse } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Validated } from "java:io.micronaut.validation";
import { NotBlank } from "java:jakarta.validation.constraints";
//end::imports[]

@Requires({ property: "spec.name", value: "datavalidationparams" })
//tag::clazz[]
@Validated // <1>
@Controller("/email")
export class EmailController {
    @Get("/send")
    send(@NotBlank recipient: string, // <2>
         @NotBlank subject: string): HttpResponse<Record<string, string>> { // <2>
        return HttpResponse.ok({ msg: "OK" });
    }
}
//end::clazz[]
