import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { WebSocketClient } from "java:io.micronaut.websocket";
import { Inject } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { ChatClientWebSocket } from "./ChatClientWebSocket";

@MicronautTest
export class SimpleTextWebSocketSpec {
    @Inject
    @Client("/")
    private wsClient!: WebSocketClient;

    @Test
    async testSimpleTextWebsocketExchange(): Promise<void> {
        // a websocket connection is established
        const fred = await first(this.wsClient.connect(ChatClientWebSocket, "/chat/stuff/fred"));
        const bob = await first(this.wsClient.connect(ChatClientWebSocket, JavaMap.of("topic", "stuff", "username", "bob")));

        // a session is established
        Assertions.assertNotNull(fred.getSession());
        Assertions.assertNotNull(fred.getSession().getId());
        Assertions.assertNotEquals(fred.getSession().getId(), bob.getSession().getId());
        Assertions.assertNotNull(fred.getRequest());
        Assertions.assertEquals("stuff", fred.getTopic());
        Assertions.assertEquals("fred", fred.getUsername());
        Assertions.assertEquals("bob", bob.getUsername());
        await eventually(() => fred.getReplies().includes("[bob] Joined!") && fred.getReplies().length === 1);

        // a message is sent
        fred.send("Hello bob!");
        await eventually(() => bob.getReplies().includes("[fred] Hello bob!") && bob.getReplies().length === 1);

        bob.send("Hi fred. How are things?");
        await eventually(() => fred.getReplies().includes("[bob] Hi fred. How are things?") && fred.getReplies().length === 2
            && bob.getReplies().includes("[fred] Hello bob!") && bob.getReplies().length === 1);
        Assertions.assertEquals("foo", await fred.sendAsync("foo"));
        Assertions.assertEquals("bar", await first(fred.sendRx("bar")));

        // the sessions are closed, and the one that stays is told
        bob.close();
        await eventually(() => fred.getReplies().includes("[bob] Disconnected!"));
        fred.close();
        await eventually(() => !bob.getSession().isOpen() && !fred.getSession().isOpen());
    }

    // Micronaut creates a client for each connection, and each is @OneObject: every client keeps its own session and
    // what it received, whichever event loop its connection is on
    @Test
    async testAClientForEachConnection(): Promise<void> {
        const names: string[] = [];
        for (let i = 0; i < 8; i++) {
            names.push("user" + i);
        }
        const clients: ChatClientWebSocket[] = [];
        for (const name of names) {
            const client = await first(this.wsClient.connect(ChatClientWebSocket, "/chat/many/" + name));
            clients.push(client);
            // each client already connected is told, before the next one connects
            await eventually(() => clients.slice(0, -1).every(c => c.getReplies().includes(`[${name}] Joined!`)));
        }
        clients.forEach((client, i) => {
            Assertions.assertEquals(names[i], client.getUsername());
            Assertions.assertEquals("many", client.getTopic());
            Assertions.assertEquals(names.slice(i + 1).map(name => `[${name}] Joined!`).join("|"), client.getReplies().join("|"));
        });
        Assertions.assertEquals(names.length, new Set(clients.map(client => client.getSession().getId())).size);

        clients[0].send("Hello all");
        await eventually(() => clients.slice(1).every(client => client.getReplies().includes("[user0] Hello all")));
        clients.forEach((client, i) => {
            Assertions.assertEquals(i === 0 ? names.length - 1 : names.length - i, client.getReplies().length, names[i]);
        });

        // One at a time: the server tells the others with broadcastSync, which waits on the event loop for the
        // writes to every other session. Sessions on several loops that close at once leave each loop waiting for
        // another, as a run of this test that closed all eight at once did.
        for (let i = 0; i < clients.length; i++) {
            clients[i].close();
            await eventually(() => !clients[i].getSession().isOpen()
                && clients.slice(i + 1).every(client => client.getReplies().includes(`[${names[i]}] Disconnected!`)));
        }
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
