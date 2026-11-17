// tag::imports[]
import { Requires, Value } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpMessage, HttpResponse, HttpStatus, MediaType, MutableHttpRequest } from "java:io.micronaut.http";
import { RouteAttributes } from "java:io.micronaut.web.router";
import { HttpRouteBuilder, HttpRoutes, ReplacingRouteRequestFilter, RequestCondition, ValueMatcher } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { Instant } from "java:java.time";
import { Set as JavaSet } from "java:java.util";
import { CompletableFuture } from "java:java.util.concurrent";
import type { int } from "micronaut";
// end::imports[]

const SHOPS = JavaSet.of("north", "south");
const ORDER = Argument.mapOf(Argument.STRING, Argument.OBJECT_ARGUMENT);

export class RoleFilter implements ReplacingRouteRequestFilter {
    filter(request: MutableHttpRequest<unknown>): HttpMessage<unknown> | null {
        const role = RouteAttributes.getRouteInfo(request) // <2>
            .get().getAttribute("role").get();
        return role === request.getHeaders().get("X-Role") ? null : HttpResponse.status(HttpStatus.FORBIDDEN);
    }
}

@Requires({ property: "spec.name", value: "ConditionRoutesTest" })
@Singleton
export class ConditionRoutes implements HttpRoutes.Required {

    constructor(@Value("${management.port}") private readonly managementPort: int) {
    }

    routes(routes: HttpRouteBuilder): void {
        // tag::where[]
        routes.GET("/search")
            .where(RequestCondition.any( // <1>
                RequestCondition.header("X-Beta"),
                RequestCondition.query("beta", "true")))
            .order(-1) // <2>
            .handle((request, pathVariables) => text("beta search"));
        routes.GET("/search", (request, pathVariables) => text("search")); // <3>
        // end::where[]

        // tag::constrain[]
        routes.path("/shops/{shop}", shop => {
            shop.constrain("shop", SHOPS); // <1>
            shop.GET("/stock", (request, pathVariables) => text("stock of " + pathVariables.getString("shop")));
        });
        routes.GET("/items/{id}")
            .constrain("id", id => Number(id) > 0) // <2>
            .order(-1)
            .handle((request, pathVariables) => text("item " + pathVariables.getLong("id")));
        routes.GET("/items/{name}", (request, pathVariables) => text("item named " + pathVariables.getString("name"))); // <3>
        // end::constrain[]

        // tag::matchers[]
        routes.GET("/downloads/{file}")
            .where(RequestCondition.header("X-Channel", ValueMatcher.oneOf("beta", "canary").ignoringCase()) // <1>
                .or(RequestCondition.cookie("channel", ValueMatcher.equalTo("beta"))))
            .where(RequestCondition.peerAddress("127.0.0.0/8", "::1")) // <2>
            .where(RequestCondition.after(Instant.parse("2026-01-01T00:00:00Z"))) // <3>
            .constrain("file", ValueMatcher.endsWith(".zip")) // <4>
            .handle((request, pathVariables) => text("download " + pathVariables.getString("file")));
        // end::matchers[]

        // tag::body[]
        routes.POST("/orders")
            .where(RequestCondition.body(ORDER, order => order.get("kind") === "express")) // <1>
            .order(-1) // <2>
            .body(ORDER)
            .handle((request, pathVariables, order) => text("express order " + order.get("id")));
        routes.POST("/orders").body(ORDER).handle((request, pathVariables, order) => text("order " + order.get("id"))); // <3>
        routes.POST("/imports")
            .where(RequestCondition.bodyText(text => text.startsWith("id,")).maxBytes(1024)) // <4>
            .consumesAll()
            .handle((request, pathVariables) => text("csv import"));
        routes.POST("/payments")
            .where(RequestCondition.bodyAsync(ORDER, order => isKnownCustomer(order.get("customer")))) // <5>
            .body(ORDER)
            .handle((request, pathVariables, order) => text("payment of " + order.get("customer")));
        // end::body[]

        // tag::attributes[]
        routes.path("/reports", reports => {
            reports.attribute("role", "auditor"); // <1>
            reports.beforeReplacing(new RoleFilter());
            reports.GET("/daily", (request, pathVariables) => text("daily report"));
            reports.GET("/salaries")
                .attribute("role", "admin") // <3>
                .handle((request, pathVariables) => text("salaries"));
        });
        // end::attributes[]

        // tag::port[]
        routes.path("/management", management => {
            management.port(this.managementPort); // <1>
            management.GET("/health", (request, pathVariables) => text("UP"));
        });
        // end::port[]
    }
}

function isKnownCustomer(customer: unknown) {
    // e.g. a lookup in a database
    return CompletableFuture.supplyAsync(() => customer === "alice");
}

function text(text: string): HttpResponse<string> {
    return HttpResponse.ok(text).contentType(MediaType.TEXT_PLAIN_TYPE);
}
