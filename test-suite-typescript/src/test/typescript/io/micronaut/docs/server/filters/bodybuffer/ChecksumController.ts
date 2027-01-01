import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";

@Requires({ property: "spec.name", value: "ChecksumFilterSpec" })
// tag::clazz[]
@Controller("/checksum")
export class ChecksumController {
    @Post({ consumes: MediaType.TEXT_PLAIN, produces: MediaType.TEXT_PLAIN })
    upload(@Body body: string): string { // <1>
        return `Received ${body.length} characters`;
    }
}
// end::clazz[]
