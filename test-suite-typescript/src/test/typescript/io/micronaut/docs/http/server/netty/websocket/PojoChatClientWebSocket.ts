import { ClientWebSocket, OnMessage, OnOpen } from "java:io.micronaut.websocket.annotation";
import { AutoCloseable } from "java:java.lang";
import { Message } from "./Message";

// The client of the test. It keeps what it received in fields, which every event loop has for itself, so the test runs
// on one event loop.
@ClientWebSocket("/pojo/chat/{topic}/{username}")
export abstract class PojoChatClientWebSocket implements AutoCloseable {

    private topic!: string;
    private username!: string;
    private replies: Message[] = [];

    @OnOpen
    onOpen(topic: string, username: string): void {
        this.topic = topic;
        this.username = username;
    }

    getTopic(): string {
        return this.topic;
    }

    getUsername(): string {
        return this.username;
    }

    getReplies(): Message[] {
        return this.replies;
    }

    @OnMessage
    onMessage(message: Message): void {
        this.replies.push(message);
    }

    abstract send(message: Message): void;

    abstract sendAsync(message: Message): Promise<Message>;

    abstract close(): void;
}
