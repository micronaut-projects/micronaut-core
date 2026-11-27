import { Singleton } from "java:jakarta.inject";
import { BASE, Converter, rateOf } from "./rates";

/** What an amount is quoted as, with the rates of the module beside this one. */
export function quote(amount: number, currency: string): string {
    return `${(amount * rateOf(currency)).toFixed(2)} ${currency} for ${amount} ${BASE}`;
}

export function converted(amount: number, currency: string): number {
    return new Converter().convert(amount, currency);
}

/** A bean that quotes: what a test asks the application for. */
@Singleton
export class Quoter {
    quote(amount: number, currency: string): string {
        return quote(amount, currency);
    }
}
