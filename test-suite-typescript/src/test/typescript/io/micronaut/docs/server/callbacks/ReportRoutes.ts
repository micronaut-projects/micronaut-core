// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, MediaType, ServerHttpRequest } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Reports } from "./Reports";
// end::imports[]

@Requires({ property: "spec.name", value: "ReportRoutesTest" })
// tag::clazz[]
@Singleton
export class ReportRoutes implements HttpRoutes.Required {
    constructor(private readonly reports: Reports) {
    }

    routes(routes: HttpRouteBuilder): void {
        routes.GET("/reports/{id}").handleAsync(async (request, pathVariables) => {
            const id = pathVariables.getString("id");
            const report = this.reports.generate(id);
            if (request instanceof ServerHttpRequest) {
                request.whenAbandoned(() => report.cancel()); // <1>
                request.whenResponseCompleted((failure) => this.reports.completed(id, failure)); // <2>
            }
            const text = await report.text;
            return HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE);
        });
    }
}
// end::clazz[]
