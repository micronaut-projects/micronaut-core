// tag::test[]
import { beforeAll, describe, expect, it } from "vitest";
import { inject } from "micronaut/test"; // <1>
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { CatsService } from "./cats";

let url: string;

beforeAll(() => {
    url = String(inject(EmbeddedServer).getURL()); // <2>
});

function post(cat: unknown, key = "secret"): Promise<Response> {
    return fetch(url + "/cats", { method: "POST", headers: { "content-type": "application/json", "x-key": key }, body: JSON.stringify(cat) });
}

describe("cats", () => {
    it("has the service as a bean, with the cat it starts with", () => {
        expect(inject(CatsService).findAll().map(cat => cat.name)).toEqual(["Tom"]); // <3>
    });

    it("creates a cat", async () => {
        const response = await post({ name: "Felix", age: 2, breed: "tuxedo" });
        expect(response.status).toBe(201);
        expect(await response.json()).toEqual({ id: 2, name: "Felix", age: 2, breed: "tuxedo" });
        expect(await (await fetch(url + "/cats/2")).json()).toMatchObject({ name: "Felix" });
    });
    // end::test[]

    it("refuses a cat without a name, and an age that is no whole number", async () => {
        expect((await post({ name: "", age: 2, breed: "tuxedo" })).status).toBe(400);
        expect((await post({ name: "Felix", age: "two", breed: "tuxedo" })).status).toBe(400);
        expect((await post({ name: "Felix", age: -1, breed: "tuxedo" })).status).toBe(400);
    });

    it("refuses a write without the key, and reads without one", async () => {
        expect((await post({ name: "Garfield", age: 7, breed: "tabby" }, "wrong")).status).toBe(403);
        expect((await fetch(url + "/cats")).status).toBe(200);
    });

    it("answers 404 for a cat it does not have", async () => {
        expect((await fetch(url + "/cats/99")).status).toBe(404);
        // and 400 for an id that is no whole number
        expect((await fetch(url + "/cats/tom")).status).toBe(400);
    });

    it("has room for as many cats as its configuration says", async () => {
        expect((await post({ name: "Garfield", age: 7, breed: "tabby" })).status).toBe(201);
        const full = await post({ name: "Sylvester", age: 5, breed: "tuxedo" });
        expect(full.status).toBe(409);
        expect(await full.json()).toEqual({ message: "There is room for 3 cats" });
    });
    // tag::test[]
});
// end::test[]
