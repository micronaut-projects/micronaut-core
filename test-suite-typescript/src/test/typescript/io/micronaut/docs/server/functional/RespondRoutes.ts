// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Singleton } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { AtomicInteger } from "java:java.util.concurrent.atomic";
// end::imports[]

@Requires({ property: "spec.name", value: "RespondRoutesTest" })
// tag::clazz[]
@Singleton
export class RespondRoutes implements HttpRoutes.Required {

    private readonly visits = new AtomicInteger();

    routes(routes: HttpRouteBuilder): void {
        routes.GET("/ping") // <1>
            .after((request, response) => response.header("Cache-Control", "max-age=60")).and() // <2>
            .respond(HttpResponse.ok("pong").contentType(MediaType.TEXT_PLAIN_TYPE));
        routes.GET("/old-ping").respond(HttpResponse.permanentRedirect(URI.create("/ping"))); // <3>
        routes.GET("/visits").respond(() =>
            HttpResponse.ok("visit " + this.visits.incrementAndGet()).contentType(MediaType.TEXT_PLAIN_TYPE)); // <4>
        routes.GET("/greetings/{name}").respond(pathVariables =>
            HttpResponse.ok("Hello " + pathVariables.getString("name")).contentType(MediaType.TEXT_PLAIN_TYPE)); // <5>
        routes.POST("/legacy/webhook").respond(HttpResponse.status(HttpStatus.GONE)); // <6>
    }
}
// end::clazz[]
