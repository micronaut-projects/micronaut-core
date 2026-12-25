import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";

@Requires({ property: "spec.name", value: "EventLoopsTest" })
@Singleton
export class Reports {
    async generate(id: string): Promise<string> {
        await Promise.resolve();
        return "report " + id;
    }
}

@Requires({ property: "spec.name", value: "EventLoopsTest" })
// tag::routes[]
@Singleton
export class HelloRoutes implements HttpRoutes.Required {
    constructor(private readonly reports: Reports) {
    }

    routes(routes: HttpRouteBuilder): void {
        routes.GET("/hello/{name}", (request, pathVariables) => // <1>
            HttpResponse.ok("Hello " + pathVariables.getString("name")));
        routes.GET("/reports/{id}").handleAsync(async (request, pathVariables) => { // <2>
            const text = await this.reports.generate(pathVariables.getString("id"));
            return HttpResponse.ok(text);
        });
    }
}
// end::routes[]
