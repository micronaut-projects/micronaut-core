import { Controller, Error as OnError, Get, QueryValue, Status } from "java:io.micronaut.http.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
import { Effect } from "effect";

// tag::error[]
export class SoldOut extends Error {
    readonly _tag = "SoldOut"; // <1>

    constructor(readonly title: string) {
        super(`${title} is sold out`);
    }
}
// end::error[]

/** A bean like any other, which knows nothing of Effect. */
@Singleton
export class Seats {
    async free(title: string): Promise<number> {
        return title === "Dune" ? 0 : 12;
    }
}

// tag::office[]
@Singleton
export class BoxOffice {
    constructor(private readonly seats: Seats) {}

    book(title: string, count: number) { // <1>
        return Effect.tryPromise(() => this.seats.free(title)).pipe( // <2>
            Effect.retry({ times: 3 }),
            Effect.timeout("2 seconds"),
            Effect.filterOrFail((free) => free >= count, () => new SoldOut(title)),
            Effect.map(() => `${count} x ${title}`),
        );
    }
}
// end::office[]

// tag::controller[]
@Controller("/box-office")
export class BoxOfficeController {
    constructor(private readonly office: BoxOffice) {}

    @Get("/{title}")
    async book(title: string, @QueryValue({ defaultValue: "1" }) count: number): Promise<string> {
        return Effect.runPromise(this.office.book(title, count)); // <1>
    }

    @Get("/{title}/waiting-list")
    async waitingList(title: string): Promise<string> {
        return Effect.runPromise(this.office.book(title, 1).pipe(
            Effect.catchTag("SoldOut", (error) => Effect.succeed(`Waiting for ${error.title}`)), // <2>
        ));
    }

    @OnError(SoldOut) // <3>
    @Status(HttpStatus.CONFLICT)
    soldOut(error: SoldOut): string {
        return error.message;
    }
}
// end::controller[]
