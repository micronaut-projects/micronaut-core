import { Body, Controller, Get, Post, QueryValue } from "java:io.micronaut.http.annotation";
import { Singleton } from "java:jakarta.inject";
import { Checked, type StandardSchema } from "micronaut";

// A schema as a library writes it, here written by hand: the property "~standard" is all Micronaut asks of it

/** What a caller sends. */
export interface TicketInput {
    title: string;
    seats?: number;
}

/** What the schema answers with: every property is there. */
export interface Ticket {
    title: string;
    seats: number;
}

// tag::schema[]
export const TicketSchema: StandardSchema<TicketInput, Ticket> = { // <1>
    "~standard": {
        version: 1,
        vendor: "docs",
        validate(value) {
            const given = (typeof value === "object" && value !== null ? value : {}) as Record<string, unknown>;
            const issues = [];
            if (typeof given.title !== "string" || given.title === "") {
                issues.push({ message: "a ticket has a title", path: ["title"] });
            }
            const seats = given.seats ?? 1; // <2>
            if (typeof seats !== "number" || !Number.isInteger(seats) || seats < 1) {
                issues.push({ message: "a ticket is for one seat or more", path: ["seats"] });
            }
            return issues.length > 0 ? { issues } : { value: { title: given.title as string, seats: seats as number } };
        },
    },
};
// end::schema[]

/** A query value is text: the schema makes it a number, and says what it is where the request has none. */
export const Limit: StandardSchema<string | undefined, number> = {
    "~standard": {
        version: 1,
        vendor: "docs",
        validate(value) {
            const limit = value === undefined ? 10 : Number(value);
            return Number.isInteger(limit) && limit > 0 ? { value: limit } : { issues: [{ message: "a limit is a whole number from 1" }] };
        },
    },
};

/** A schema that looks something up, and so answers with a promise. */
export const FreeTitle: StandardSchema<TicketInput, Ticket> = {
    "~standard": {
        version: 1,
        vendor: "docs",
        async validate(value) {
            const checked = await TicketSchema["~standard"].validate(value);
            if (checked.issues === undefined && checked.value.title === "Sold out") {
                return { issues: [{ message: "no seat is left", path: [{ key: "title" }] }] };
            }
            return checked;
        },
    },
};

@Singleton
export class Desk {
    // tag::method[]
    sell(@Checked(TicketSchema) ticket: Ticket): string { // <1>
        return `${ticket.seats} x ${ticket.title}`;
    }
    // end::method[]

    resell(input: TicketInput): string {
        // a call from TypeScript is checked as one from Java is
        return this.sell(input as Ticket);
    }

    late(@Checked(FreeTitle) ticket: Ticket): string {
        return ticket.title;
    }
}

// tag::routes[]
@Controller("/tickets")
export class TicketController {

    @Post("/")
    book(@Body @Checked(TicketSchema) ticket: Ticket): Ticket { // <1>
        return ticket;
    }

    @Get("/")
    list(@QueryValue @Checked(Limit) limit: number): number[] { // <2>
        return Array.from({ length: limit }, (ignored, index) => index + 1);
    }

    @Post("/free")
    async bookFree(@Body @Checked(FreeTitle) ticket: Ticket): Promise<Ticket> { // <3>
        return ticket;
    }
    // end::routes[]

    // tag::response[]
    @Get("/{title}/receipt")
    receipt(title: string): Response { // <1>
        if (title === "none") {
            return Response.json({ message: "No such ticket" }, { status: 404 });
        }
        return new Response(`Ticket for ${title}\n`, { headers: { "content-type": "text/plain", "x-ticket": title } });
    }

    @Get({ value: "/export", produces: ["text/csv"] })
    export(): ReadableStream<Uint8Array> { // <2>
        const encoder = new TextEncoder();
        const rows = ["title,seats\n", "Dune,2\n", "Emma,1\n"];
        return new ReadableStream<Uint8Array>({
            pull(controller) {
                const row = rows.shift();
                if (row === undefined) {
                    controller.close();
                } else {
                    controller.enqueue(encoder.encode(row));
                }
            },
        });
    }
    // end::response[]

    @Get("/stream")
    async stream(): Promise<Response> {
        return new Response(this.export(), { status: 203, headers: { "content-type": "text/csv" } });
    }
// tag::routes[]
}
// end::routes[]
