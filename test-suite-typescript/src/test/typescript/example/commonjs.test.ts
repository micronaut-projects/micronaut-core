import { expectTypeOf } from "expect-type";
// @ts-expect-error the package has no declarations
import picomatch from "picomatch";
import { describe, expect, it } from "vitest";

// Two packages in the CommonJS format, which Vitest depends on: one whose exports are a function with members, and one
// the TypeScript compiler wrote, which hands on the exports of its other files.
describe("a package in the CommonJS format", () => {
    it("is what it exports", () => {
        const matches = picomatch("src/**/*.{ts,js}");
        expect(matches("src/example/books.ts")).toBe(true);
        expect(matches("src/example/books.css")).toBe(false);
        expect(picomatch.scan("!./foo/*.js").negated).toBe(true);
    });

    it("has the names its source exports", () => {
        expect(() => expectTypeOf(1).toEqualTypeOf<number>()).not.toThrow();
    });
});
