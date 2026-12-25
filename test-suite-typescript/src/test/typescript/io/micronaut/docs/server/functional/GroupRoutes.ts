// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { MutablePropagatedContext, PropagatedContext, PropagatedContextElement } from "java:io.micronaut.core.propagation";
import { HttpResponse, HttpStatus, MediaType, MutableHttpRequest } from "java:io.micronaut.http";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { String as JavaString, Thread } from "java:java.lang";
import { URI } from "java:java.net";
import type { long } from "micronaut";
// end::imports[]

@Introspected
export class GroupItem {
    constructor(readonly id: long, readonly name: string) {
    }
}

/**
 * The tenant of a request, propagated to the filters and the handlers.
 */
export class Tenant implements PropagatedContextElement {
    constructor(readonly id: string) {
    }
}

function text(text: string): HttpResponse<any> {
    return HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE);
}

@Requires({ property: "spec.name", value: "GroupRoutesTest" })
@Singleton
export class GroupRoutes implements HttpRoutes.Required {
    routes(routes: HttpRouteBuilder): void {
        // tag::groups[]
        routes.path("/api", api => { // <1>
            api.beforeReplacing((request: MutableHttpRequest<any>, propagatedContext: MutablePropagatedContext) => { // <2>
                const tenant = request.getHeaders().get("X-Tenant");
                if (tenant == null) {
                    return HttpResponse.badRequest("Missing tenant");
                }
                propagatedContext.add(new Tenant(tenant));
                return null;
            });
            api.after((request, response) => response.header("X-Api", "v1")); // <3>

            api.GET("/orders", (request, pathVariables) =>
                text("orders of " + PropagatedContext.get().get(Tenant).id));

            api.path("/admin", admin => { // <4>
                admin.beforeReplacing(request => "admin" === request.getHeaders().get("X-Role")
                    ? null
                    : HttpResponse.status(HttpStatus.FORBIDDEN));
                admin.GET("/users", (request, pathVariables) => text("users"));
            });

            api.GET("/reports/{id}")
                .before(request => { // <5>
                    request.getHeaders().add("X-Report-Format", "summary");
                })
                .and()
                .afterReplacing((request, response) => // <6>
                    response.getStatus() === HttpStatus.OK && request.getHeaders().contains("X-Legacy")
                        ? HttpResponse.status(HttpStatus.GONE)
                        : null)
                .and()
                .handle((request, pathVariables) =>
                    text("report " + pathVariables.getInt("id") + " as " + request.getHeaders().get("X-Report-Format")));

            api.GET("/", (request, pathVariables) => text("api of " + PropagatedContext.get().get(Tenant).id)); // <7>
        });
        // end::groups[]

        // tag::groupSettings[]
        routes.path("/notes", notes => {
            notes.consumes(MediaType.TEXT_PLAIN_TYPE).produces(MediaType.TEXT_PLAIN_TYPE); // <1>
            notes.executeOn(TaskExecutors.BLOCKING); // <2>

            notes.POST("/").body(JavaString).handle((request, pathVariables, text) => HttpResponse.ok("saved " + text));
            notes.POST("/items")
                .consumes(MediaType.APPLICATION_JSON_TYPE) // <3>
                .body(GroupItem).handle((request, pathVariables, item) => HttpResponse.ok("saved " + item.name));
            notes.GET("/count")
                .nonBlocking() // <4>
                .handle((request, pathVariables) => HttpResponse.ok("1"));

            notes.path("/drafts", drafts => {
                drafts.GET("/", (request, pathVariables) => HttpResponse.ok([new GroupItem(1, "draft")]));
                drafts.produces(MediaType.APPLICATION_JSON_TYPE); // <5>
            });
        });
        // end::groupSettings[]

        // tag::serverFilters[]
        routes.serverFilter("/api/**").order(100) // <1>
            .after((request, response) => response.header("X-Served-By", "api"));

        routes.serverFilter("/v1/**").preMatching() // <2>
            .before(request => {
                request.uri(URI.create(request.getUri().toString().replace(/^\/v1/, "/api")));
            });
        // end::serverFilters[]

        // tag::filterExecutor[]
        routes.GET("/audit/{id}")
            .before(request => { // <1>
                request.setAttribute("audit-thread", Thread.currentThread().getName());
            })
            .executeOn(TaskExecutors.BLOCKING) // <2>
            .and() // <3>
            .after((request, response) => response.header("X-Audited", "true"))
            .and()
            .handle((request, pathVariables) =>
                text("audited on " + request.getAttribute("audit-thread", JavaString).orElse("none")));
        // end::filterExecutor[]
    }
}
