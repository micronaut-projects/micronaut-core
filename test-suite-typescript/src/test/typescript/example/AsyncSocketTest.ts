import { OneObject } from "java:io.micronaut.context.typescript";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Client } from "java:io.micronaut.http.client.annotation";
import { AsyncWebSocketClient, WebSocketSession } from "java:io.micronaut.websocket";
import { ClientWebSocket, OnMessage, OnOpen, ServerWebSocket } from "java:io.micronaut.websocket.annotation";
import { AutoCloseable } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";

@ServerWebSocket("/example/echo")
export class EchoServer {
    @OnMessage
    onMessage(message: string, session: WebSocketSession): void {
        session.sendAsync(`echo ${message}`);
    }
}

@ClientWebSocket("/example/echo")
@OneObject
export abstract class EchoClient implements AutoCloseable {
    private readonly replies: string[] = [];

    @OnOpen
    onOpen(): void {
    }

    @OnMessage
    onMessage(message: string): void {
        this.replies.push(message);
    }

    getReplies(): string[] {
        return this.replies;
    }

    send(message: string): void {
        provided();
    }

    close(): void {
        provided();
    }
}

@MicronautTest
export class AsyncSocketTest {
    @Inject
    @Client("/")
    private client!: AsyncWebSocketClient;

    @Test
    async connects(): Promise<void> {
        const echo = await this.client.connect(EchoClient, "/example/echo");
        echo.send("hello");
        for (let tries = 0; tries < 100 && echo.getReplies().length === 0; tries++) {
            await new Promise<void>((resolve) => setTimeout(resolve, 20));
        }
        Assertions.assertEquals("echo hello", echo.getReplies()[0]);
        echo.close();
    }
}
