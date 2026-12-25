import { expect, it } from "vitest";

// Two tests that JUnit is told of one by one, each as Vitest ends it, so that it times each
it("waits", async () => {
    await new Promise((resolve) => setTimeout(resolve, 300));
    expect(true).toBe(true);
});

it("follows", () => {
    expect(1 + 1).toBe(2);
});
