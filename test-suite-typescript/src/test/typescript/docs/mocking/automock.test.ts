import { expect, it, vi } from "vitest";
import { quote } from "./quotes";
import * as rates from "./rates";

// without a factory, what stands in is what Vitest makes of the module itself: its functions and the methods of its
// classes are mocks that return nothing, and what is no function is what it was
vi.mock("./rates");

it("a module that is mocked without a factory has mocks for its functions", () => {
    expect(vi.isMockFunction(rates.rateOf)).toBe(true);
    expect(rates.rateOf("EUR")).toBeUndefined();
    expect(rates.BASE).toBe("USD");
    expect(new rates.Converter().convert(1, "EUR")).toBeUndefined();
});

it("which a test gives what they return", () => {
    vi.mocked(rates.rateOf).mockReturnValue(3);
    expect(quote(1, "EUR")).toBe("3.00 EUR for 1 USD");
    expect(rates.rateOf).toHaveBeenLastCalledWith("EUR");
});
