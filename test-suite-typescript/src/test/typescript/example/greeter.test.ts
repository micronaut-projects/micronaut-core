import { beforeEach, describe, expect, it, vi } from "vitest";
import { inject, test } from "micronaut/test";
import { Greeter } from "./greeter";

// A test file written against Vitest. It runs inside the application, on an event loop, and asks for its beans.
describe("the greeter", () => {
    let greeter: Greeter;

    beforeEach(() => {
        greeter = inject(Greeter);
    });

    it("greets", () => {
        expect(greeter).toBeInstanceOf(Greeter);
        expect(greeter.greet("Sam")).toBe("Hello Sam");
    });

    it("greets later", async () => {
        await expect(greeter.greetLater("Sam")).resolves.toBe("Hello Sam");
    });

    test("is given what a test asks for by name", ({ inject }) => {
        expect(inject(Greeter).greet("Ada")).toMatch(/^Hello/);
    });

    // the snapshot is kept in __snapshots__/greeter.test.ts.snap, beside this file
    it("greets as it did", () => {
        expect({ greeting: greeter.greet("Sam") }).toMatchSnapshot();
    });

    it.each(["Ada", "Sam"])("greets %s by name", (name) => {
        expect(greeter.greet(name)).toContain(name);
    });

    describe("when it is watched", () => {
        it("is called once for each greeting", () => {
            const greet = vi.spyOn(greeter, "greet");
            greeter.greet("Sam");
            expect(greet).toHaveBeenCalledExactlyOnceWith("Sam");
        });
    });

    it.skip("is not written yet", () => {
    });
});
