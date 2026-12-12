import { describe, expect, it } from "vitest";
import { Assertions } from "java:org.junit.jupiter.api";

// Tests that fail, to see what JUnit is told. The build leaves the package out; VitestReportingTest runs the file.
describe("failures", () => {
    it("compares objects", () => {
        expect({ title: "Dune", pages: 412 }).toEqual({ title: "Dune", pages: 421 });
    });

    it("throws after an await", async () => {
        await Promise.resolve();
        throw new TypeError("thrown by the test");
    });

    it("fails softly, twice", () => {
        expect.soft(1).toBe(2);
        expect.soft("a").toBe("b");
    });

    it("passes", () => {
        expect(1 + 2).toBe(3);
    });

    it("fails an assertion of JUnit", () => {
        Assertions.assertEquals("one", "two");
    });
});
