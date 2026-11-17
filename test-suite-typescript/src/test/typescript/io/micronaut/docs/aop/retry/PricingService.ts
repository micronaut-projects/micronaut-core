import { CircuitBreaker } from "java:io.micronaut.retry.annotation";
import { Singleton } from "java:jakarta.inject";
import { BigDecimal } from "java:java.math";
import { NoSuchElementException } from "java:java.util";
import { Warehouse } from "./Warehouse";

@Singleton
export class PricingService {

    private readonly warehouse: Warehouse;

    constructor(warehouse: Warehouse) {
        this.warehouse = warehouse;
    }

    // tag::window[]
    @CircuitBreaker({ name: "pricing",
        attempts: "1", // <1>
        reset: "30s",
        requestVolumeThreshold: "4", // <2>
        failureRatio: "0.5", // <3>
        successThreshold: "2", // <4>
        skipOn: NoSuchElementException }) // <5>
    async price(sku: string): Promise<BigDecimal> {
        return this.warehouse.price(sku);
    }
    // end::window[]
}
