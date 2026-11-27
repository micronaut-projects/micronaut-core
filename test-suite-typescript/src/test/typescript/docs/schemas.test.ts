import { beforeAll, describe, expect, it } from "vitest";
import { inject } from "micronaut/test";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { SchemaValidationException } from "java:io.micronaut.context.typescript";
import { Desk } from "./schemas";

let url: string;

async function post(path: string, body?: unknown): Promise<Response> {
    return fetch(url + path, { method: "POST", headers: { "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
}

async function issues(response: Response): Promise<string[]> {
    const answer = await response.json();
    return answer._embedded.errors.map((error: { message: string }) => error.message);
}

beforeAll(() => {
    url = String(inject(EmbeddedServer).getURL());
});

describe("a parameter that a schema checks", () => {
    it("is given what the schema answers with", async () => {
        expect(await (await post("/tickets", { title: "Dune" })).json()).toEqual({ title: "Dune", seats: 1 });
        expect(await (await post("/tickets", { title: "Emma", seats: 3, row: "unknown to the schema" })).json()).toEqual({ title: "Emma", seats: 3 });
    });

    it("is refused with the status 400 and what the schema found", async () => {
        const refused = await post("/tickets", { title: "", seats: 0.5 });
        expect(refused.status).toBe(400);
        expect(await issues(refused)).toEqual(["ticket.title: a ticket has a title", "ticket.seats: a ticket is for one seat or more"]);
    });

    it("is undefined to the schema where the request has nothing", async () => {
        const none = await post("/tickets");
        expect(none.status).toBe(400);
        expect(await issues(none)).toEqual(["ticket.title: a ticket has a title"]);
        expect(await (await fetch(url + "/tickets")).json()).toHaveLength(10);
    });

    it("is the text of a query value, which the schema converts", async () => {
        expect(await (await fetch(url + "/tickets?limit=3")).json()).toEqual([1, 2, 3]);
        const refused = await fetch(url + "/tickets?limit=few");
        expect(refused.status).toBe(400);
        expect(await issues(refused)).toEqual(["limit: a limit is a whole number from 1"]);
    });

    it("waits for a schema that answers with a promise, where the method is async", async () => {
        expect(await (await post("/tickets/free", { title: "Dune", seats: 2 })).json()).toEqual({ title: "Dune", seats: 2 });
        const refused = await post("/tickets/free", { title: "Sold out" });
        expect(refused.status).toBe(400);
        expect(await issues(refused)).toEqual(["ticket.title: no seat is left"]);
    });

    it("is checked where TypeScript calls the method", () => {
        const desk = inject(Desk);
        expect(desk.resell({ title: "Dune" })).toBe("1 x Dune");
        let thrown: unknown;
        try {
            desk.resell({ title: "", seats: 2 });
        } catch (e) {
            thrown = e;
        }
        expect(thrown).toBeInstanceOf(SchemaValidationException);
        const failure = thrown as SchemaValidationException;
        expect(failure.message).toBe("Desk.sell: ticket.title: a ticket has a title");
        expect([...failure.getIssues()].map((issue) => `${issue.path()}|${issue.message()}`)).toEqual(["ticket.title|a ticket has a title"]);
    });

    it("refuses a schema that answers with a promise where the method is not async", () => {
        expect(() => inject(Desk).late({ title: "Dune", seats: 1 })).toThrow("The schema that checks the parameter ticket of Desk.late answers with a promise: declare the method async");
    });
});

describe("a route that answers with a Response or a stream of the web", () => {
    it("says the status, the headers and a body it holds whole", async () => {
        const receipt = await fetch(url + "/tickets/Dune/receipt");
        expect(receipt.status).toBe(200);
        expect(receipt.headers.get("content-type")).toBe("text/plain");
        expect(receipt.headers.get("x-ticket")).toBe("Dune");
        expect(receipt.headers.get("content-length")).toBe("16");
        expect(await receipt.text()).toBe("Ticket for Dune\n");
        const missing = await fetch(url + "/tickets/none/receipt");
        expect(missing.status).toBe(404);
        expect(await missing.json()).toEqual({ message: "No such ticket" });
    });

    it("writes a ReadableStream as it is read", async () => {
        const exported = await fetch(url + "/tickets/export");
        expect(exported.headers.get("content-type")).toBe("text/csv");
        expect(exported.headers.get("content-length")).toBeNull();
        expect(await exported.text()).toBe("title,seats\nDune,2\nEmma,1\n");
    });

    it("writes a Response whose body is a stream, also from an async route", async () => {
        const streamed = await fetch(url + "/tickets/stream");
        expect(streamed.status).toBe(203);
        expect(streamed.headers.get("content-type")).toBe("text/csv");
        expect(await streamed.text()).toBe("title,seats\nDune,2\nEmma,1\n");
    });
});
