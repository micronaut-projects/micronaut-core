// tag::imports[]
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Path } from "java:java.nio.file";
import { UUID } from "java:java.util";
// end::imports[]

@Requires({ property: "spec.name", value: "FormRoutesTest" })
// tag::clazz[]
@Singleton
export class FormRoutes implements HttpRoutes.Required {
    constructor(@Value("${uploads.directory}") private readonly uploads: Path) {
    }

    routes(routes: HttpRouteBuilder): void {
        routes.POST("/forms/signup").form().handle((request, pathVariables, form) => // <1>
            HttpResponse.ok("Welcome " + form.getString("name") + ", " + form.getInt("age", 18))
                .contentType(MediaType.TEXT_PLAIN_TYPE));

        routes.POST("/forms/profile").consumes(MediaType.MULTIPART_FORM_DATA_TYPE).body().handleAsync(async (request, pathVariables, body) => {
            const form = await body.form(); // <2>
            const avatar = form.getFile("avatar"); // <3>
            const bytes = await avatar.bytes(1024 * 1024);
            return HttpResponse.ok(form.getString("name") + " sent " + avatar.fileName() + ", " + bytes.length + " bytes")
                .contentType(MediaType.TEXT_PLAIN_TYPE);
        });

        routes.POST("/forms/upload").consumes(MediaType.MULTIPART_FORM_DATA_TYPE).body().handleAsync(async (request, pathVariables, body) => {
            const destination = this.uploads.resolve(UUID.randomUUID() + ".upload");
            const found = await body.parts() // <4>
                .part("file", part => part.file().transferTo(destination)); // <5>
            return found
                ? HttpResponse.created(destination.getFileName().toString()).contentType(MediaType.TEXT_PLAIN_TYPE)
                : HttpResponse.badRequest("no file");
        });
    }
}
// end::clazz[]
