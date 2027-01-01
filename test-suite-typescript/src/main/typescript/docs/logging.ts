import { Singleton } from "java:jakarta.inject";
// tag::logger[]
import { Logger } from "micronaut";

const log = new Logger("docs.logging.audit"); // <1>
// end::logger[]

/** Sold out, which is an error of the stockroom and not of the caller. */
export class SoldOut extends Error {
}

// tag::console[]
@Singleton
export class Stockroom {
    private readonly stock = new Map<string, number>([["salt", 3]]);

    take(sku: string, quantity: number): number {
        console.debug("taking %d of %s", quantity, sku); // <1>
        const left = (this.stock.get(sku) ?? 0) - quantity;
        if (left < 0) {
            console.warn("%s is sold out", sku);
            throw new SoldOut(sku);
        }
        this.stock.set(sku, left);
        return left;
    }
}
// end::console[]

@Singleton
export class Till {
    constructor(private readonly stockroom: Stockroom) {
    }

    // tag::fields[]
    sell(tenant: string, sku: string, quantity: number): boolean {
        const forTenant = log.with({ tenant }); // <2>
        try {
            const left = this.stockroom.take(sku, quantity);
            forTenant.info("Sold", { sku, quantity, left }); // <3>
            return true;
        } catch (error) {
            forTenant.error("Not sold", { sku, quantity }, error); // <4>
            return false;
        } finally {
            forTenant.debug(() => `asked for ${quantity} of ${sku}`); // <5>
        }
    }
    // end::fields[]
}
