import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
// indented as the body of the method below, so that the page shows both at the same depth
        // tag::exceptions[]
        import { IllegalStateException } from "java:java.lang";

        // end::exceptions[]

@Requires({ property: "spec.name", value: "JavaImportsTest" })
@Singleton
export class Inventory {
    private readonly stock = new Map<string, number>([["tea", 1]]);

    reserve(sku: string): void {
        const left = this.stock.get(sku) ?? 0;
        if (left === 0) {
            throw new IllegalStateException(sku + " is sold out");
        }
    }
}

@Requires({ property: "spec.name", value: "JavaImportsTest" })
@Singleton
export class Orders {
    constructor(private readonly inventory: Inventory) {
    }

    order(sku: string): string {
        // tag::exceptions[]
        try {
            this.inventory.reserve(sku);
        } catch (e) {
            if (e instanceof IllegalStateException) {
                return e.getMessage();
            }
            throw e;
        }
        // end::exceptions[]
        return "reserved " + sku;
    }
}
