import { expect, it, vi } from "vitest";
import { converted, quote } from "./quotes";

// a part of a module: the factory is handed what imports the module itself
vi.mock("./rates", async (importOriginal) => {
    const actual = await importOriginal<typeof import("./rates")>();
    return { ...actual, BASE: "CHF" };
});

it("a factory keeps what it takes from the module itself", () => {
    expect(quote(10, "EUR")).toBe("9.00 EUR for 10 CHF");
    expect(converted(10, "EUR")).toBe(9);
    expect(() => quote(1, "JPY")).toThrow("no rate of JPY");
});
