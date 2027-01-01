import { Property } from "java:io.micronaut.context.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { URI } from "java:java.net";
import { HttpClient, WebSocket, WebSocketHandshakeException } from "java:java.net.http";
import { AfterAll, Assertions, BeforeAll, Test } from "java:org.junit.jupiter.api";
import { WebSocketRoutesClient } from "./WebSocketRoutesClient";

@Property({ name: "spec.name", value: "WebSocketRoutesTest" })
@MicronautTest
export class WebSocketRoutesTest {
    private static http: HttpClient;

    @Inject
    private server!: EmbeddedServer;

    @BeforeAll
    static start(): void {
        WebSocketRoutesTest.http = HttpClient.newHttpClient();
    }

    @AfterAll
    static stop(): void {
        WebSocketRoutesTest.http.shutdownNow();
    }

    @Test
    async theHandlersAnswerTheConnection(): Promise<void> {
        const messages = new WebSocketRoutesClient();
        const ws = await this.connect("/echo/World", messages);
        Assertions.assertEquals("Hello World", await messages.next());
        await ws.sendText("hi", true);
        Assertions.assertEquals("echo hi", await messages.next());
        await ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
    }

    @Test
    async theFiltersOfTheRouteApplyToTheUpgrade(): Promise<void> {
        try {
            await this.connect("/private", new WebSocketRoutesClient());
            Assertions.fail("the upgrade was not rejected");
        } catch (e) {
            if (!(e instanceof WebSocketHandshakeException)) {
                throw e;
            }
            Assertions.assertEquals(403, e.getResponse().statusCode());
        }

        const messages = new WebSocketRoutesClient();
        const ws = await this.connect("/private", messages, "secret");
        Assertions.assertEquals("welcome", await messages.next());
        await ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
    }

    @Test
    async theMessagesAreStreams(): Promise<void> {
        const ticks = new WebSocketRoutesClient();
        const ticking = await this.connect("/ticks", ticks);
        Assertions.assertEquals("tick 1", await ticks.next());
        Assertions.assertEquals("tick 2", await ticks.next());
        Assertions.assertEquals("tick 3", await ticks.next());
        await ticking.sendClose(WebSocket.NORMAL_CLOSURE, "done");

        const upper = new WebSocketRoutesClient();
        const ws = await this.connect("/upper", upper);
        await ws.sendText("hello", true);
        await ws.sendText("world", true);
        Assertions.assertEquals("HELLO", await upper.next());
        Assertions.assertEquals("WORLD", await upper.next());
        await ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
    }

    @Test
    async theJobsAreHandledConcurrently(): Promise<void> {
        const messages = new WebSocketRoutesClient();
        const ws = await this.connect("/jobs", messages);
        await ws.sendText("1", true);
        await ws.sendText("2", true);
        // up to 4 at the same time: in any order
        const done = [await messages.next(), await messages.next()].sort();
        Assertions.assertEquals("done 1,done 2", done.join());
        await ws.sendClose(WebSocket.NORMAL_CLOSURE, "done");
    }

    private connect(path: string, messages: WebSocketRoutesClient, token?: string): PromiseLike<WebSocket> {
        const builder = WebSocketRoutesTest.http.newWebSocketBuilder();
        if (token !== undefined) {
            builder.header("X-Token", token);
        }
        return builder.buildAsync(URI.create("ws://localhost:" + this.server.getPort() + path), messages);
    }
}
