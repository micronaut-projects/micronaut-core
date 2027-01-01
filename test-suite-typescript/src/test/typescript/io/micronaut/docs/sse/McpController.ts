import { Requires } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";

// Java's controller returns an HttpResponse whose body is a publisher of events, to add a header to the stream. A
// controller written in TypeScript cannot: the route is registered as a function, whose emitter takes the header.
@Requires({ property: "spec.name", value: "AsyncEventStreamSpec" })
@Singleton
export class McpController implements HttpRoutes.Required {

    routes(routes: HttpRouteBuilder): void {
        routes.POST("/mcp").body(Argument.STRING).sse((request, pathVariables, message, events) => {
            events.header("Mcp-Session-Id", "abc-123");
            events.send("progress");
            events.send("done");
        });
    }
}
