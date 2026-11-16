import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Controller, Get, RouteCondition } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "RouteConditionControllerSpec" })
// tag::class[]
@Controller("/api")
export class RouteConditionController {
    @Get("/hello")
    @RouteCondition("#{request.parameters.getFirst('v').orElse(null) != '2'}")
    helloV1(): string {
        return "Hello v1";
    }

    @Get("/hello")
    @RouteCondition("#{request.parameters.getFirst('v').orElse(null) == '2'}") // <1>
    helloV2(): string {
        return "Hello v2";
    }
}
// end::class[]
