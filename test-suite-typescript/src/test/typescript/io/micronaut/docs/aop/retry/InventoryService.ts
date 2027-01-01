import { CircuitBreaker } from "java:io.micronaut.retry.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Warehouse } from "./Warehouse";

@Singleton
export class InventoryService {

    private readonly warehouse: Warehouse;

    constructor(warehouse: Warehouse) {
        this.warehouse = warehouse;
    }

    // tag::named[]
    @CircuitBreaker({ name: "inventory", attempts: "2" }) // <1>
    async stock(sku: string): Promise<int> {
        return this.warehouse.stock(sku);
    }

    @CircuitBreaker({ name: "inventory" }) // <2>
    async reserve(sku: string): Promise<void> {
        this.warehouse.reserve(sku);
    }
    // end::named[]
}
