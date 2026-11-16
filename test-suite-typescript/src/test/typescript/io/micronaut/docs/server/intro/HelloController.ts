import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "HelloControllerSpec" })
// tag::class[]
@Controller("/hello") // <1>
export class HelloController {
    @Get({ produces: MediaType.TEXT_PLAIN }) // <2>
    index(): string {
        return "Hello World"; // <3>
    }
}
// end::class[]
