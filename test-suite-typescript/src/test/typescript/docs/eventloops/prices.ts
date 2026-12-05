import { Requires } from "java:io.micronaut.context.annotation";
// tag::prices[]
import { EveryLoop } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";

// end::prices[]
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "EventLoopsTest" })
// tag::prices[]
@Singleton
export class Prices {
    private readonly cache = new Map<string, number>();

    @EveryLoop
    clear(): void {
        this.cache.clear();
    }
// end::prices[]

    // what the test calls: each call is made on one loop
    price(sku: string): number {
        let price = this.cache.get(sku);
        if (price === undefined) {
            price = sku.length * 10;
            this.cache.set(sku, price);
        }
        return price;
    }

    cached(): int {
        return this.cache.size;
    }
// tag::prices[]
}
// end::prices[]
