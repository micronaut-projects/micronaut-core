import { afterAll, beforeAll, describe, expect, it } from "vitest";

// Hooks of suites that fail, to see what JUnit is told. The build leaves the package out; VitestReportingTest runs
// the file.
describe("a suite whose beforeAll throws", () => {
    beforeAll(() => {
        throw new Error("thrown before all");
    });

    it("is skipped", () => {
        expect(1 + 2).toBe(3);
    });
});

describe("a suite whose afterAll throws", () => {
    afterAll(() => {
        throw new Error("thrown after all");
    });

    it("passes before it", () => {
        expect(1 + 2).toBe(3);
    });
});
