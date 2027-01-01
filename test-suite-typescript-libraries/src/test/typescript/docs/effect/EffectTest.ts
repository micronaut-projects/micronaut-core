import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Exchange } from "./exchange";
import { FullArchive, REQUESTS } from "./FullArchive";

@Property({ name: "spec.name", value: "EffectTest" })
// every event loop has a semaphore of its own: on one loop the requests wait for each other
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class EffectTest {
    constructor(
        private readonly server: EmbeddedServer,
        private readonly exchange: Exchange,
        private readonly archive: FullArchive,
    ) {}

    @Test
    async anEffectAnswersARoute(): Promise<void> {
        Assertions.assertEquals("200 3 x Emma", await this.get("/box-office/Emma?count=3"));
    }

    @Test
    async anErrorOfAnEffectIsHandledInItAndByItsClass(): Promise<void> {
        Assertions.assertEquals("409 Dune is sold out", await this.get("/box-office/Dune"));
        Assertions.assertEquals("200 Waiting for Dune", await this.get("/box-office/Dune/waiting-list"));
    }

    @Test
    async aBeanIsAService(): Promise<void> {
        Assertions.assertEquals(50, await this.exchange.convert(2, "CZK"));
    }

    @Test
    async aBeanCalledFromAnEffectSeesItsOwnRequest(): Promise<void> {
        const names = Array.from({ length: REQUESTS }, (ignored, index) => `r${index}`);
        const answers = await Promise.all(names.map((name) => this.get(`/reports/${name}`)));
        Assertions.assertEquals(names.map((name) => `200 ${name} for /reports/${name}`).join("\n"), answers.join("\n"));
        Assertions.assertEquals(REQUESTS - 2, this.archive.waiting);
    }

    @Test
    async aSchemaChecksABody(): Promise<void> {
        Assertions.assertEquals("200 2 x Dune", await this.post("/orders", { title: "Dune", seats: 2 }));
        const refused = await this.post("/orders", { title: "", seats: 20 });
        Assertions.assertTrue(refused.startsWith("400 "), refused);
        Assertions.assertTrue(refused.includes("order.title: ") && refused.includes("order.seats: "), refused);
    }

    @Test
    async aStreamIsSentAsItIsMade(): Promise<void> {
        Assertions.assertEquals("200 3\n2\n1\n", await this.get("/orders/countdown"));
    }

    private async get(path: string): Promise<string> {
        const response = await fetch(this.server.getURL() + path);
        return `${response.status} ${await response.text()}`;
    }

    private async post(path: string, body: unknown): Promise<string> {
        const response = await fetch(this.server.getURL() + path, {
            method: "POST",
            headers: { "content-type": "application/json" },
            body: JSON.stringify(body),
        });
        return `${response.status} ${await response.text()}`;
    }
}
