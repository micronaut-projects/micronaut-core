import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "producesspec" })
// tag::clazz[]
@Controller("/produces")
export class ProducesController {
    @Get // <1>
    index(): HttpResponse<string> {
        return HttpResponse.ok<string>().body('{"msg":"This is JSON"}');
    }

    @Produces(MediaType.TEXT_HTML)
    @Get("/html") // <2>
    html(): string {
        return "<html><title><h1>HTML</h1></title><body></body></html>";
    }

    @Get({ value: "/xml", produces: MediaType.TEXT_XML }) // <3>
    xml(): string {
        return "<html><title><h1>XML</h1></title><body></body></html>";
    }
}
// end::clazz[]
