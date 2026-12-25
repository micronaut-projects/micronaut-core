import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Carts } from "./carts";
import { Prices } from "./prices";
import { Visits } from "./visits";

// The beans of the page on event loops and state. The test calls them from its own thread, which is no event loop:
// each call is carried to a loop.
@Property({ name: "spec.name", value: "EventLoopsTest" })
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "4" })
@MicronautTest
export class EventLoopsTest {
    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private visits!: Visits;

    @Inject
    private prices!: Prices;

    @Inject
    private carts!: Carts;

    @Test
    aBeanWithOneObjectKeepsItsState(): void {
        const first = this.visits.visit();
        for (let i = 1; i < 20; i++) {
            Assertions.assertEquals(first + i, this.visits.visit());
        }
    }

    @Test
    aMethodMarkedEveryLoopRunsOnEachLoop(): void {
        const calls = 64;
        let cached = 0;
        for (let i = 0; i < calls; i++) {
            Assertions.assertEquals(30, this.prices.price("tea"));
        }
        for (let i = 0; i < calls; i++) {
            cached += this.prices.cached();
        }
        Assertions.assertTrue(cached > 0);
        this.prices.clear();
        for (let i = 0; i < calls; i++) {
            Assertions.assertEquals(0, this.prices.cached());
        }
    }

    @Test
    anObjectCreatedWithNewIsHandedBackAsItWas(): void {
        const cart = this.carts.open();
        cart.add("tea").add("milk");
        Assertions.assertEquals(2, this.carts.count(cart));
    }

    @Test
    async theFunctionsOfTheRoutesAnswer(): Promise<void> {
        Assertions.assertEquals("Hello Sam", await this.client.retrieve(HttpRequest.GET("/hello/Sam")));
        Assertions.assertEquals("report 7", await this.client.retrieve(HttpRequest.GET("/reports/7")));
    }
}
