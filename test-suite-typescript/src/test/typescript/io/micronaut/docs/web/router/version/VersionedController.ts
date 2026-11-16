import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Version } from "java:io.micronaut.core.version.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "VersionedControllerSpec" })
// tag::clazz[]
@Controller("/versioned")
export class VersionedController {
    @Version("1") // <1>
    @Get("/hello")
    helloV1(): string {
        return "helloV1";
    }

    @Version("2") // <2>
    @Get("/hello")
    helloV2(): string {
        return "helloV2";
    }
// end::clazz[]
}
