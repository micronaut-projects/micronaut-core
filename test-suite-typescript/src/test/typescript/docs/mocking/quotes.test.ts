// tag::mock[]
import { describe, expect, it, vi } from "vitest";
import { inject } from "micronaut/test";
import { converted, quote, Quoter } from "./quotes";
import { rateOf } from "./rates";

vi.mock("./rates", () => ({ // <1>
    BASE: "GBP",
    rateOf: vi.fn(() => 2),
    Converter: class {
        convert(): number {
            return 7;
        }
    }
}));

describe("a quote", () => {
    it("is made with what stands in for the rates", () => {
        expect(quote(10, "JPY")).toBe("20.00 JPY for 10 GBP"); // <2>
        expect(rateOf).toHaveBeenCalledWith("JPY");
        expect(converted(1, "EUR")).toBe(7);
    });

    it("is made by a bean with the same", () => {
        expect(inject(Quoter).quote(5, "CHF")).toBe("10.00 CHF for 5 GBP"); // <3>
    });

    it("can be made with the rates themselves", async () => {
        const actual = await vi.importActual<typeof import("./rates")>("./rates"); // <4>
        expect(actual.rateOf("EUR")).toBe(0.9);
        expect(actual.BASE).toBe("USD");
    });
});
// end::mock[]
