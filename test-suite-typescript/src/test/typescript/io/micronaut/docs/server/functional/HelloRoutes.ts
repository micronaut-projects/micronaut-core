// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, MediaType } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

@Requires({ property: "spec.name", value: "HelloRoutesTest" })
// tag::clazz[]
@Singleton
export class HelloRoutes implements HttpRoutes.Required {
    routes(routes: HttpRouteBuilder): void {
        routes.GET("/hello/{name}", (request, pathVariables) =>
            HttpResponse.ok("Hello " + pathVariables.getString("name")).contentType(MediaType.TEXT_PLAIN_TYPE));
    }
}
// end::clazz[]
