// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import { BodyElements } from "java:io.micronaut.http.body";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { Event } from "java:io.micronaut.http.sse";
import { TaskExecutors, TaskScheduler } from "java:io.micronaut.scheduling";
import { HttpRouteBuilder, HttpRoutes } from "java:io.micronaut.web.router.builder";
import { Named, Singleton } from "java:jakarta.inject";
import { Duration } from "java:java.time";
import { Optional } from "java:java.util";
import { CompletableFuture } from "java:java.util.concurrent";
// end::imports[]

@Requires({ property: "spec.name", value: "StreamRoutesTest" })
// tag::clazz[]
@Singleton
export class StreamRoutes implements HttpRoutes.Required {
    constructor(@Named(TaskExecutors.SCHEDULED) private readonly scheduler: TaskScheduler) {
    }

    routes(routes: HttpRouteBuilder): void {
        routes.GET("/countdown/{from}").sse(async (request, pathVariables, events) => { // <1>
            events.keepOpen();
            for (let i = pathVariables.getInt("from"); i > 0; i--) {
                await events.send(Event.of(i).id(String(i))); // <2>
            }
            events.complete();
        });
        routes.GET("/ticks").sse((request, pathVariables, events) => {
            events.keepOpen().heartbeat(Duration.ofSeconds(15)); // <3>
            let count = 0;
            const ticks = this.scheduler.scheduleAtFixedRate(Duration.ZERO, Duration.ofMillis(10), () => {
                const tick = ++count;
                if (tick > 3) {
                    events.complete(); // <4>
                } else if (events.isWritable()) { // <5>
                    events.send("tick " + tick);
                }
            });
            events.onClose(error => ticks.cancel(false)); // <6>
        });
        routes.POST("/words").consumes(MediaType.TEXT_PLAIN_TYPE).body(Argument.STRING).sse((request, pathVariables, text, events) => { // <7>
            for (const word of text.split(" ")) {
                events.send(word);
            }
        });
        routes.POST("/messages").consumes(MediaType.TEXT_PLAIN_TYPE)
            .produces(MediaType.TEXT_EVENT_STREAM_TYPE, MediaType.APPLICATION_JSON_TYPE) // <11>
            .body(Argument.STRING).sse((request, pathVariables, message, events) => {
            events.header("Session-Id", "s-1"); // <9>
            switch (message) {
                case "notify":
                    events.respond(HttpResponse.accepted()); // <10>
                    break;
                case "ping":
                    events.respond(HttpResponse.ok({ result: "pong" }));
                    break;
                default:
                    events.send("received " + message);
            }
        });
        routes.GET("/orders/{id}/updates").sse((request, pathVariables, events) => {
            const id = pathVariables.getInt("id");
            if (id !== 1) {
                throw new HttpStatusException(HttpStatus.NOT_FOUND, "No order " + id); // <12>
            }
            events.send("order " + id + " shipped");
        });
        routes.GET("/jobs/{id}").sse((request, pathVariables, events) => {
            events.send("started");
            if (pathVariables.getInt("id") !== 1) {
                events.send(Event.of("the job failed").name("error")); // <13>
                return;
            }
            events.send("done");
        });
        routes.GET("/feed").sse((request, pathVariables, events) => {
            const last = Number(events.lastEventId().orElse("0")); // <14>
            for (let i = last + 1; i <= 3; i++) {
                const event = Event.of("item " + i).id(String(i));
                if (i === last + 1) {
                    event.retry(Duration.ofSeconds(5)); // <15>
                }
                events.send(event);
            }
        });
        routes.GET("/numbers", (request, pathVariables) => {
            const numbers = [1, 2, 3].values();
            return HttpResponse.ok(BodyElements.of(() => { // <8>
                const next = numbers.next();
                return CompletableFuture.completedFuture(next.done ? Optional.empty<number>() : Optional.of(next.value));
            }));
        });
    }
}
// end::clazz[]
