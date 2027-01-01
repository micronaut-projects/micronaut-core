import { describe, expect, it, vi } from "vitest";

// Tests that pass and leave a failure behind that nothing handles, to see what JUnit is told. The build leaves the
// package out; VitestReportingTest runs the file.
const fails = async (message: string): Promise<never> => {
    throw new Error(message);
};

describe("a suite that leaves failures behind", () => {
    it("does not await a promise", () => {
        void fails("not awaited");
        expect(1 + 2).toBe(3);
    });

    it("handles a promise", async () => {
        const handled = fails("handled");
        await expect(handled).rejects.toThrow("handled");
        fails("caught").catch(() => undefined);
    });

    it("starts a timer that throws", async () => {
        setTimeout(() => {
            throw new TypeError("thrown by a timer");
        }, 1);
        await new Promise((resolve) => setTimeout(resolve, 20));
    });

    it("leaves a promise as the file ends", () => {
        vi.useFakeTimers();
        void fails("left at the end");
    });
});
