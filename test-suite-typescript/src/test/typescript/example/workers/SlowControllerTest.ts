import { Property } from "java:io.micronaut.context.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { System } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@Property({ name: "spec.name", value: "SlowControllerTest" })
@Property({ name: "micronaut.typescript.workers", value: "3" })
@MicronautTest
export class SlowControllerTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aRouteThatBlocksRunsOffTheEventLoops(): Promise<void> {
        const blocking = await this.client.retrieve("/slow/blocking/10");
        const quick = await this.client.retrieve("/slow/quick");

        Assertions.assertTrue(quick!.includes("eventLoopGroup"), quick!);
        Assertions.assertFalse(blocking!.includes("eventLoopGroup"), blocking!);
    }

    @Test
    async theEventLoopsAnswerWhileRoutesBlock(): Promise<void> {
        const started = System.currentTimeMillis();
        let unblocked = false;
        const blocked: PromiseLike<string | null>[] = [];
        for (let i = 0; i < 3; i++) {
            blocked.push(this.client.retrieve("/slow/blocking/800"));
        }
        const all = Promise.all(blocked).then(() => {
            unblocked = true;
        });
        for (let i = 0; i < 20; i++) {
            await this.client.retrieve("/slow/quick");
        }
        // every event loop has answered while the three routes still block
        Assertions.assertFalse(unblocked);
        await all;
        const took = System.currentTimeMillis() - started;

        // three workers block at the same time: one after another they would take 2.4 seconds
        Assertions.assertTrue(took < 2000, "the blocking routes took " + took + " ms");
    }

    @Test
    async whatIsAwaitedGoesOnOffTheEventLoops(): Promise<void> {
        const threads = await this.client.retrieve("/slow/later");

        Assertions.assertFalse(threads!.includes("eventLoopGroup"), threads!);
    }

    @Test
    async aWorkerHasItsOwnObject(): Promise<void> {
        const first = await this.client.retrieve("/slow/counted");
        const second = await this.client.retrieve("/slow/counted");

        // one request at a time finds the first worker free
        Assertions.assertEquals("1", first);
        Assertions.assertEquals("2", second);
    }
}
