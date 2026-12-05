import { describe, expect, it } from "vitest";

const running: string[] = [];
const overlapping: string[] = [];

async function run(name: string): Promise<void> {
    running.push(name);
    await new Promise((resolve) => setTimeout(resolve, 100));
    if (running.length === 2) {
        overlapping.push(name);
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
    running.splice(running.indexOf(name), 1);
}

describe("concurrent tests", () => {
    it.concurrent("overlaps the second", async ({ expect }) => {
        await run("first");
        expect(overlapping).toContain("first");
    });

    it.concurrent("overlaps the first", async ({ expect }) => {
        await run("second");
        expect(overlapping).toContain("second");
    });
});

describe("and after them", () => {
    it("has run both at once", () => {
        expect(overlapping.sort()).toEqual(["first", "second"]);
    });
});
