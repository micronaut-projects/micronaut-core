import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { Event } from "java:io.micronaut.http.sse";
import { Book } from "../docs/books";

// Routes that publish server-sent events. An async generator is a publisher to Micronaut, and each item it yields
// is an event: an Event, since Micronaut writes a plain string as it is.
// tag::events[]
@Controller("/ticker")
export class TickerController {
    @Get("/words/{text}")
    @Produces("text/event-stream") // <1>
    async *words(text: string): AsyncIterable<Event<string>> {
        for (const word of text.split(" ")) {
            await new Promise<void>((resolve) => setTimeout(resolve, 2));
            yield Event.of(word); // <2>
        }
    }

    @Get("/arrivals")
    @Produces("text/event-stream")
    async *arrivals(): AsyncIterable<Event<Book>> {
        for (const book of [new Book("Dune", 412), new Book("Emma", 474)]) {
            await new Promise<void>((resolve) => setTimeout(resolve, 2));
            yield Event.of(book).name("arrived").id(book.title); // <3>
        }
    }
    // end::events[]

    @Get("/forever")
    @Produces("text/event-stream")
    async *forever(): AsyncIterable<Event<string>> {
        for (let tick = 1; ; tick++) {
            await new Promise<void>((resolve) => setTimeout(resolve, 2));
            yield Event.of(`tick ${tick}`);
        }
    }
// tag::close[]
}
// end::close[]
