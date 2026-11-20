import { Requires } from "java:io.micronaut.context.annotation";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";

@Requires({ property: "spec.name", value: "AsyncTest" })
@Singleton
export class TickRoutes implements HttpRoutes.Required {
    routes(routes: HttpRouteBuilder): void {
        // tag::ticks[]
        async function* ticks(): AsyncGenerator<string> {
            for (let i = 1; i <= 3; i++) {
                yield "tick " + i;
            }
        }

        routes.GET("/ticks").webSocket(ws => ws.onOpen((session, request) => session.sendAllAsync(ticks())));
        // end::ticks[]
    }
}
