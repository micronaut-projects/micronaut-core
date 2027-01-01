import { beforeAll, describe, expect, it } from "vitest";
import { inject } from "micronaut/test";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";

// The tests run inside the application and call it over HTTP, as a client would: a bean of a request exists
// only while a request is served.
let url: string;

async function get(path: string, tenant?: string): Promise<Response> {
    return fetch(url + path, { headers: tenant === undefined ? {} : { "x-tenant": tenant } });
}

// What the requests of a tenant left when they ended, once the server has let go of them
async function ended(tenant: string): Promise<string[]> {
    for (let attempt = 0; ; attempt++) {
        const all: string[] = await (await get("/visits/ended")).json();
        const left = all.filter((line) => line.startsWith(tenant + ": "));
        if (left.length > 0 || attempt === 40) {
            return left;
        }
        await new Promise((resolve) => setTimeout(resolve, 25));
    }
}

beforeAll(() => {
    url = String(inject(EmbeddedServer).getURL());
});

describe("a bean of a request", () => {
    it("is created for the request, with the request at hand", async () => {
        expect(await (await get("/visits/who", "ada")).text()).toBe("ada");
        expect(await (await get("/visits/who")).text()).toBe("nobody");
    });

    it("is one object for the filter, the route and a singleton the route calls, before and after a wait", async () => {
        const response = await get("/visits/price/salt?wait=20", "bob");
        expect(await response.text()).toBe("salt for bob");
        expect(response.headers.get("x-notes")).toBe("came for /visits/price/salt; asked for salt; priced salt; same visit");
    });

    it("is the same object where the route runs off the event loop", async () => {
        const response = await get("/visits/stock/salt", "carol");
        const visit = response.headers.get("x-visit");
        expect(await response.text()).toBe(`salt for carol, visit ${visit}`);
        expect(response.headers.get("x-notes")).toBe("came for /visits/stock/salt; counted salt");
    });

    it("is created once for a request and destroyed once, when the request has been answered", async () => {
        const first = await get("/visits/who", "dave");
        const second = await get("/visits/who", "dave");
        expect(Number(second.headers.get("x-visit")) - Number(first.headers.get("x-visit"))).toBe(1);
        expect(await ended("dave")).toEqual(["dave: came for /visits/who", "dave: came for /visits/who"]);
    });

    it("is the one of its own request where many are served at once", async () => {
        const tenants = Array.from({ length: 24 }, (ignored, index) => `tenant-${index}`);
        const answers = await Promise.all(tenants.map(async (tenant, index) => {
            const response = await get(`/visits/price/${tenant}-article?wait=${5 + (index * 7) % 30}`, tenant);
            return [await response.text(), response.headers.get("x-notes")];
        }));
        tenants.forEach((tenant, index) => {
            expect(answers[index]).toEqual([`${tenant}-article for ${tenant}`,
                `came for /visits/price/${tenant}-article; asked for ${tenant}-article; priced ${tenant}-article; same visit`]);
        });
    });

    it("is handed the request where it asks for it", async () => {
        const response = await fetch(url + "/visits/agent", { headers: { "user-agent": "probe/1.0" } });
        expect(await response.text()).toBe("probe/1.0");
    });
});
