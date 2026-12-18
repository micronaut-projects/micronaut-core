// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { CrossOrigin } from "java:io.micronaut.http.server.cors";
// end::imports[]

@Requires({ property: "spec.name", value: "CorsControllerSpec" })
// tag::controller[]
@Controller("/hello")
export class CorsController {
    @CrossOrigin("https://myui.com") // <1>
    @Get({ produces: MediaType.TEXT_PLAIN }) // <2>
    cors(): string {
        return "Welcome to the worlds of CORS";
    }

    @Produces(MediaType.TEXT_PLAIN)
    @Get("/nocors") // <3>
    nocorstoday(): string {
        return "No more CORS for you";
    }
}
// end::controller[]
