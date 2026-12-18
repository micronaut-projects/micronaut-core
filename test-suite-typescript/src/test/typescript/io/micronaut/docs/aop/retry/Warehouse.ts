import { Singleton } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { BigDecimal } from "java:java.math";
import { NoSuchElementException } from "java:java.util";
import type { int } from "micronaut";

/**
 * A remote warehouse of the circuit breaker examples: it fails for what it keeps offline.
 *
 * Java's warehouse fails while a test has not made it available, and counts its calls. Both are state that one
 * call leaves for the next, of which a bean written in TypeScript has a copy for each event loop: here what is
 * asked for decides.
 */
@Singleton
export class Warehouse {

    stock(sku: string): int {
        Warehouse.find(sku);
        return 10;
    }

    reserve(sku: string): void {
        Warehouse.find(sku);
    }

    ship(order: string): string {
        return "tracking-" + Warehouse.find(order);
    }

    price(sku: string): BigDecimal {
        Warehouse.find(sku);
        return BigDecimal.TEN;
    }

    private static find(id: string): string {
        if (id === "offline") {
            throw new IllegalStateException("Warehouse unavailable");
        }
        if (id === "unknown") {
            throw new NoSuchElementException("Unknown: " + id);
        }
        return id;
    }
}
