import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { WebSocketClient, WebSocketSession } from "java:io.micronaut.websocket";
import { ClientWebSocket, OnMessage, OnOpen } from "java:io.micronaut.websocket.annotation";
import { Inject } from "java:jakarta.inject";
import { AutoCloseable } from "java:java.lang";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";

// The client of the test. It keeps its session and what it received in fields, which every event loop has for
// itself, so it is no example of the guide, and the test runs on one event loop.
@ClientWebSocket("/chat/{topic}/{username}")
export abstract class ChatClient implements AutoCloseable {

    private session!: WebSocketSession;
    private request!: HttpRequest<any>;
    private topic!: string;
    private username!: string;
    private replies: string[] = [];

    @OnOpen
    onOpen(topic: string, username: string,
           session: WebSocketSession, request: HttpRequest<any>): void {
        this.topic = topic;
        this.username = username;
        this.session = session;
        this.request = request;
    }

    getTopic(): string {
        return this.topic;
    }

    getUsername(): string {
        return this.username;
    }

    getReplies(): string[] {
        return this.replies;
    }

    getSession(): WebSocketSession {
        return this.session;
    }

    getRequest(): HttpRequest<any> {
        return this.request;
    }

    @OnMessage
    onMessage(message: string): void {
        this.replies.push(message);
    }

    abstract send(message: string): void;

    abstract sendAsync(message: string): Promise<string>;

    abstract close(): void;
}

@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class SimpleTextWebSocketSpec {
    @Inject
    @Client("/")
    private wsClient!: WebSocketClient;

    @Test
    async testSimpleTextWebsocketExchange(): Promise<void> {
        // a websocket connection is established
        const fred = await first(this.wsClient.connect(ChatClient, "/chat/stuff/fred"));
        const bob = await first(this.wsClient.connect(ChatClient, JavaMap.of("topic", "stuff", "username", "bob")));

        // a session is established
        Assertions.assertNotNull(fred.getSession());
        Assertions.assertNotNull(fred.getSession().getId());
        Assertions.assertNotEquals(fred.getSession().getId(), bob.getSession().getId());
        Assertions.assertNotNull(fred.getRequest());
        Assertions.assertEquals("stuff", fred.getTopic());
        Assertions.assertEquals("fred", fred.getUsername());
        Assertions.assertEquals("bob", bob.getUsername());
        await eventually(() => fred.getReplies().includes("[bob] Joined!"));
        Assertions.assertEquals(1, fred.getReplies().length);

        // a message is sent
        fred.send("Hello bob!");
        await eventually(() => bob.getReplies().includes("[fred] Hello bob!"));
        Assertions.assertEquals(1, bob.getReplies().length);

        bob.send("Hi fred. How are things?");
        await eventually(() => fred.getReplies().includes("[bob] Hi fred. How are things?"));
        Assertions.assertEquals(2, fred.getReplies().length);
        Assertions.assertTrue(bob.getReplies().includes("[fred] Hello bob!"));
        Assertions.assertEquals(1, bob.getReplies().length);
        Assertions.assertEquals("foo", await fred.sendAsync("foo"));

        // the sessions are closed, and the one that stays is told
        bob.close();
        await eventually(() => fred.getReplies().includes("[bob] Disconnected!"));
        fred.close();
        await eventually(() => !bob.getSession().isOpen() && !fred.getSession().isOpen());
    }
}

async function first<T>(publisher: AsyncIterable<T>): Promise<T> {
    for await (const item of publisher) {
        return item;
    }
    return Assertions.fail("the publisher completed without an item");
}

// waits, without blocking the event loop, until the condition holds
async function eventually(condition: () => boolean): Promise<void> {
    const deadline = Date.now() + 15_000;
    while (!condition() && Date.now() < deadline) {
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    Assertions.assertTrue(condition());
}
