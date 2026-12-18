// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus } from "java:io.micronaut.http";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { String as JavaString } from "java:java.lang";
// end::imports[]

@Requires({ property: "spec.name", value: "WebSocketRoutesTest" })
@Singleton
export class WebSocketRoutes implements HttpRoutes.Required {
    routes(routes: HttpRouteBuilder): void {
        // tag::echo[]
        routes.GET("/echo/{name}").webSocket(ws => ws // <1>
            .onOpen((session, request) => // <2>
                session.sendAsync("Hello " + session.getUriVariables().get("name", JavaString).orElseThrow()))
            .onMessage(JavaString, (session, message) => session.sendAsync("echo " + message)) // <3>
            .onError((session, error) => session.sendAsync("error " + error.getMessage())) // <4>
            .onClose((session, reason) => null)); // <5>
        // end::echo[]

        // tag::filter[]
        routes.GET("/private")
            .beforeReplacing(request => request.getHeaders().contains("X-Token") // <1>
                ? null
                : HttpResponse.status(HttpStatus.FORBIDDEN))
            .and()
            .webSocket(ws => ws
                .onOpen((session, request) => session.sendAsync("welcome")));
        // end::filter[]

        // tag::streams[]
        routes.GET("/ticks").webSocket(ws => ws
            .onOpen((session, request) => session.sendAllAsync(ticks()))); // <1>
        routes.GET("/upper").webSocket(ws => ws
            .onMessageStream(JavaString, (session, messages) => // <2>
                session.sendAllAsync(upperCase(messages)))); // <3>
        // end::streams[]

        // tag::delivery[]
        routes.GET("/jobs")
            .executeOn(TaskExecutors.BLOCKING) // <1>
            .webSocket(ws => ws
                .maxConcurrentMessages(4) // <2>
                .maxPendingMessages(32) // <3>
                .onMessage(JavaString, (session, job) => session.sendAsync("done " + job)));
        // end::delivery[]
    }
}

// tag::streams[]

async function* ticks(): AsyncGenerator<string> {
    for (let i = 1; i <= 3; i++) {
        yield "tick " + i;
    }
}

async function* upperCase(messages: AsyncIterable<JavaString>): AsyncGenerator<string> {
    for await (const message of messages) {
        yield message.toUpperCase();
    }
}
// end::streams[]
