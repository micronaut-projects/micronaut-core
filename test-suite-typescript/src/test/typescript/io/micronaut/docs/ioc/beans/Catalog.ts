// tag::class[]
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Catalog<T> {
    prices: number[] = [];
    items: T[] = [];
}
// end::class[]
