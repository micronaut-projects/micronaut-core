import { OneObject } from "java:io.micronaut.context.typescript";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Client } from "java:io.micronaut.http.client.annotation";
import { AsyncWebSocketClient } from "java:io.micronaut.websocket";
import { ClientWebSocket, OnMessage, OnOpen } from "java:io.micronaut.websocket.annotation";
import { AutoCloseable } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { provided } from "micronaut";

@ClientWebSocket("/example/echo/{name}")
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
        const echo = await this.client.connect(EchoClient, "/example/echo/test");
        echo.send("hello");
        for (let tries = 0; tries < 100 && echo.getReplies().length === 0; tries++) {
            await new Promise<void>((resolve) => setTimeout(resolve, 20));
        }
        Assertions.assertEquals("test: hello", echo.getReplies()[0]);
        echo.close();
    }
}
