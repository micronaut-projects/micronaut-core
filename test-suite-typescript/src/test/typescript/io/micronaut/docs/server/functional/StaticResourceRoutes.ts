// tag::imports[]
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { StaticResources } from "java:io.micronaut.http.server.routes";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

@Requires({ property: "spec.name", value: "StaticResourceRoutesTest" })
// tag::clazz[]
@Singleton
export class StaticResourceRoutes implements HttpRoutes.Required {
    constructor(@Value("${site.directory}") private readonly siteDirectory: string) {
    }

    routes(routes: HttpRouteBuilder): void {
        // tag::resources[]
        routes.GET("/assets") // <1>
            .after((request, response) => response.header("X-Assets", "true")).and() // <2>
            .resources(StaticResources.classpath("functional-static/assets") // <3>
                .cacheControl("public, max-age=31536000, immutable")); // <4>

        routes.GET("/site").resources(StaticResources.fileSystem(this.siteDirectory)); // <5>
        // end::resources[]

        // tag::group[]
        routes.path("/manual", manual => {
            manual.produces(MediaType.APPLICATION_JSON_TYPE); // <1>
            manual.executeOn(TaskExecutors.BLOCKING); // <2>
            manual.after((request, response) => response.header("X-Manual", "true")); // <3>
            manual.GET("").resources(StaticResources.classpath("functional-static/manual")); // <4>
        });
        // end::group[]

        // tag::hidden[]
        routes.GET("/public").resources(StaticResources.fileSystem(this.siteDirectory).hiddenFiles(true)); // <1>
        // end::hidden[]
    }
}
// end::clazz[]
