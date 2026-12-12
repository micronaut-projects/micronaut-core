import { Property } from "java:io.micronaut.context.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { WebSocketClient } from "java:io.micronaut.websocket";
import { Inject } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Message } from "./Message";
import { PojoChatClientWebSocket } from "./PojoChatClientWebSocket";

@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class PojoWebSocketSpec {
    @Inject
    @Client("/")
    private wsClient!: WebSocketClient;

    @Test
    async testPojoWebsocketExchange(): Promise<void> {
        // a websocket connection is established
        const fred = await first(this.wsClient.connect(PojoChatClientWebSocket, "/pojo/chat/stuff/fred"));
        const bob = await first(this.wsClient.connect(PojoChatClientWebSocket, JavaMap.of("topic", "stuff", "username", "bob")));

        // a session is established
        Assertions.assertEquals("stuff", fred.getTopic());
        Assertions.assertEquals("fred", fred.getUsername());
        Assertions.assertEquals("bob", bob.getUsername());
        await eventually(() => received(fred, "[bob] Joined!"));
        Assertions.assertEquals(1, fred.getReplies().length);

        // a message is sent
        fred.send(new Message("Hello bob!"));
        await eventually(() => received(bob, "[fred] Hello bob!"));
        Assertions.assertTrue(received(fred, "[bob] Joined!"));
        Assertions.assertFalse(received(fred, "[fred] Hello bob!"));
        Assertions.assertFalse(received(bob, "[bob] Joined!"));

        bob.send(new Message("Hi fred. How are things?"));
        await eventually(() => received(fred, "[bob] Hi fred. How are things?"));
        Assertions.assertFalse(received(bob, "[bob] Hi fred. How are things?"));
        Assertions.assertTrue(received(bob, "[fred] Hello bob!"));
        Assertions.assertEquals("foo", (await fred.sendAsync(new Message("foo"))).text);

        bob.close();
        fred.close();
    }
}

function received(client: PojoChatClientWebSocket, text: string): boolean {
    return client.getReplies().some(message => message.text === text);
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
