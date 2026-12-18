// tag::rates[]
/** What a currency is worth. A module of functions and a class: no bean, so nothing of the application stands in for it. */
export const BASE = "USD";

export function rateOf(currency: string): number {
    if (currency !== "EUR") {
        throw new RangeError(`no rate of ${currency}`);
    }
    return 0.9;
}

export class Converter {
    convert(amount: number, currency: string): number {
        return amount * rateOf(currency);
    }
}
// end::rates[]
