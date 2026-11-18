// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { SingleResult } from "java:io.micronaut.core.async.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { WebSocketSession } from "java:io.micronaut.websocket";
import { ClientWebSocket, OnMessage, OnOpen } from "java:io.micronaut.websocket.annotation";
import { AutoCloseable } from "java:java.lang";
// end::imports[]
import { provided } from "micronaut";

// tag::class[]
@ClientWebSocket("/chat/{topic}/{username}") // <1>
@OneObject
export abstract class ChatClientWebSocket implements AutoCloseable { // <2>

    private session!: WebSocketSession;
    private request!: HttpRequest<any>;
    private topic!: string;
    private username!: string;
    private replies: string[] = [];

    @OnOpen
    onOpen(topic: string, username: string,
           session: WebSocketSession, request: HttpRequest<any>): void { // <3>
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
        this.replies.push(message); // <4>
    }

// end::class[]
    abstract send(message: string): void;

    abstract sendAsync(message: string): Promise<string>;

    @SingleResult
    sendRx(message: string): AsyncIterable<string> {
        return provided();
    }

    abstract close(): void;
}
