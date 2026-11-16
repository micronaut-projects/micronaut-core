//tag::clazz[]
import { Argument } from "java:io.micronaut.core.type";
import { WebSocketBroadcaster, WebSocketSession } from "java:io.micronaut.websocket";
import { OnClose, OnMessage, OnOpen, ServerWebSocket } from "java:io.micronaut.websocket.annotation";

@ServerWebSocket("/chat/{topic}/{username}") // <1>
export class ChatServerWebSocket {

    constructor(private readonly broadcaster: WebSocketBroadcaster) {
    }

    @OnOpen // <2>
    onOpen(topic: string, username: string, session: WebSocketSession): void {
        const msg = `[${username}] Joined!`;
        this.broadcaster.broadcastSync(msg, this.isValid(topic, session));
    }

    @OnMessage // <3>
    onMessage(topic: string, username: string,
              message: string, session: WebSocketSession): void {
        const msg = `[${username}] ${message}`;
        this.broadcaster.broadcastSync(msg, this.isValid(topic, session)); // <4>
    }

    @OnClose // <5>
    onClose(topic: string, username: string, session: WebSocketSession): void {
        const msg = `[${username}] Disconnected!`;
        this.broadcaster.broadcastSync(msg, this.isValid(topic, session));
    }

    private isValid(topic: string, session: WebSocketSession): (s: WebSocketSession) => boolean {
        return s => s !== session &&
            topic.toLowerCase() === s.getUriVariables().get("topic", Argument.STRING).orElse(null)?.toLowerCase();
    }
}
//end::clazz[]
