import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Controller, Get } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "BackwardCompatibleControllerSpec" })
// tag::class[]
@Controller("/hello")
export class BackwardCompatibleController {
    @Get({ uris: ["/{name}", "/person/{name}"] }) // <1>
    hello(name: string): string { // <2>
        return `Hello, ${name}`;
    }
}
// end::class[]
