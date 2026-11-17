import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { CircuitBreakerRegistry, CircuitState } from "java:io.micronaut.retry";
import { CircuitOpenException } from "java:io.micronaut.retry.exception";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { IllegalStateException } from "java:java.lang";
import { BigDecimal } from "java:java.math";
import { NoSuchElementException } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { InventoryClient } from "./InventoryClient";
import { InventoryService } from "./InventoryService";
import { PricingService } from "./PricingService";

// What a promise is rejected with, where Java's test has assertThrows
async function thrownBy(promise: Promise<unknown>): Promise<unknown> {
    try {
        await promise;
    } catch (e) {
        return e;
    }
    return Assertions.fail("nothing was thrown");
}

// The configuration of the guide. Java's test starts a context for each test; here the tests share one, and each
// has a circuit of its own. The warehouse fails for the item "offline" where Java's fails until the test makes it
// available, and its calls are not counted: see Warehouse.
@MicronautTest
@Property({ name: "micronaut.retry.circuit-breakers.inventory.reset", value: "30s" })
@Property({ name: "micronaut.retry.circuit-breakers.inventory.attempts", value: "1" })
@Property({ name: "micronaut.retry.circuit-breakers.shipping.reset", value: "30s" })
@Property({ name: "micronaut.retry.circuit-breakers.shipping.request-volume-threshold", value: "4" })
@Property({ name: "micronaut.retry.circuit-breakers.shipping.failure-ratio", value: "0.5" })
@Property({ name: "micronaut.retry.circuit-breakers.shipping.success-threshold", value: "2" })
@Property({ name: "micronaut.retry.circuit-breakers.shipping.skip-on", value: "java.util.NoSuchElementException" })
export class NamedCircuitBreakerTest {

    @Inject
    private context!: ApplicationContext;

    @Test
    async testMethodsOfOneNameShareTheCircuit(): Promise<void> {
        const service = this.context.getBean(InventoryService);
        const client = this.context.getBean(InventoryClient);
        const registry = this.context.getBean(CircuitBreakerRegistry);

        // the attempt and its two retries fail and open the circuit
        Assertions.assertInstanceOf(IllegalStateException, await thrownBy(service.stock("offline")));
        Assertions.assertEquals(CircuitState.OPEN, registry.findState("inventory").orElseThrow());

        // the other method and the registry fail fast, without calling the warehouse, which has apples
        const e = Assertions.assertInstanceOf(IllegalStateException, await thrownBy(service.reserve("apple")));
        Assertions.assertEquals("Warehouse unavailable", e.getMessage());
        Assertions.assertThrows(IllegalStateException, () => client.stock("apple"));
    }

    @Test
    testGuardReportsOutcomesToARollingWindow(): void {
        const client = this.context.getBean(InventoryClient);
        const registry = this.context.getBean(CircuitBreakerRegistry);

        // two failures: the window of four calls is not full
        Assertions.assertThrows(IllegalStateException, () => client.ship("offline"));
        Assertions.assertThrows(IllegalStateException, () => client.ship("offline"));
        Assertions.assertEquals(CircuitState.CLOSED, registry.findState("shipping").orElseThrow());

        // a skipOn exception counts as a success
        Assertions.assertThrows(NoSuchElementException, () => client.ship("unknown"));
        const snapshot = registry.findSnapshot("shipping").orElseThrow();
        Assertions.assertEquals(3, snapshot.calls());
        Assertions.assertEquals(2, snapshot.failures());
        Assertions.assertEquals(CircuitState.CLOSED, snapshot.state());

        // the fourth call fills the window: two failures of four reach the ratio 0.5
        Assertions.assertEquals("tracking-order-1", client.ship("order-1"));
        Assertions.assertEquals(CircuitState.OPEN, registry.findState("shipping").orElseThrow());

        // the guard fails fast
        Assertions.assertThrows(CircuitOpenException, () => client.ship("order-1"));
    }

    @Test
    async testRollingWindowOnTheAnnotation(): Promise<void> {
        const service = this.context.getBean(PricingService);
        const registry = this.context.getBean(CircuitBreakerRegistry);

        // two calls that fail after their retry: the window of four calls is not full
        Assertions.assertInstanceOf(IllegalStateException, await thrownBy(service.price("offline")));
        Assertions.assertInstanceOf(IllegalStateException, await thrownBy(service.price("offline")));
        const window = registry.findSnapshot("pricing").orElseThrow();
        Assertions.assertEquals(CircuitState.CLOSED, window.state());
        Assertions.assertEquals(2, window.calls());
        Assertions.assertEquals(2, window.failures());

        // a skipOn exception counts as a success
        Assertions.assertInstanceOf(NoSuchElementException, await thrownBy(service.price("unknown")));
        Assertions.assertEquals(CircuitState.CLOSED, registry.findState("pricing").orElseThrow());

        // the fourth call fills the window: two failures of four reach the ratio 0.5
        Assertions.assertEquals(BigDecimal.TEN, await service.price("apple"));
        const snapshot = registry.findSnapshot("pricing").orElseThrow();
        Assertions.assertEquals(CircuitState.OPEN, snapshot.state());
        Assertions.assertEquals(4, snapshot.requestVolumeThreshold());
        Assertions.assertEquals(1, snapshot.openedCount());

        // the open circuit fails fast, without calling the warehouse, which has apples
        Assertions.assertInstanceOf(IllegalStateException, await thrownBy(service.price("apple")));
    }
}
