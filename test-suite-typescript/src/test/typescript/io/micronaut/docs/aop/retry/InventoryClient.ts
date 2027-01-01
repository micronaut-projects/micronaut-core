import { CircuitBreakerGuard, CircuitBreakerOperations, CircuitBreakerRegistry } from "java:io.micronaut.retry";
import { Singleton } from "java:jakarta.inject";
import { RuntimeException } from "java:java.lang";
import type { int } from "micronaut";
import { Warehouse } from "./Warehouse";

@Singleton
export class InventoryClient {

    private readonly warehouse: Warehouse;
    private readonly inventory: CircuitBreakerOperations;
    private readonly shipping: CircuitBreakerGuard;

    // tag::registry[]
    constructor(registry: CircuitBreakerRegistry, warehouse: Warehouse) {
        this.warehouse = warehouse;
        this.inventory = registry.circuitBreaker("inventory"); // <1>
        this.shipping = registry.guard("shipping"); // <2>
    }

    stock(sku: string): int {
        return this.inventory.execute(() => this.warehouse.stock(sku)); // <3>
    }
    // end::registry[]

    // tag::guard[]
    ship(order: string): string {
        const permit = this.shipping.acquire(); // <1>
        try {
            const tracking = this.warehouse.ship(order);
            permit.onSuccess(); // <2>
            return tracking;
        } catch (e) {
            if (e instanceof RuntimeException) {
                permit.onFailure(e); // <3>
            }
            throw e;
        }
    }
    // end::guard[]
}
