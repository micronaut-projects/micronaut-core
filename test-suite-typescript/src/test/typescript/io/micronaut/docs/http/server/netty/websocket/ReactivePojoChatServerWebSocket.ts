import { Argument } from "java:io.micronaut.core.type";
import { WebSocketBroadcaster, WebSocketSession } from "java:io.micronaut.websocket";
import { OnClose, OnMessage, OnOpen, ServerWebSocket } from "java:io.micronaut.websocket.annotation";
import { Message } from "./Message";

@ServerWebSocket("/pojo/chat/{topic}/{username}")
export class ReactivePojoChatServerWebSocket {

    constructor(private readonly broadcaster: WebSocketBroadcaster) {
    }

    @OnOpen
    onOpen(topic: string, username: string,
           session: WebSocketSession): AsyncIterable<Message> {
        const text = `[${username}] Joined!`;
        const message = new Message(text);
        return this.broadcaster.broadcast(message, this.isValid(topic, session));
    }

    // tag::onmessage[]
    @OnMessage
    onMessage(topic: string, username: string,
              message: Message, session: WebSocketSession): AsyncIterable<Message> {
        const text = `[${username}] ${message.text}`;
        const newMessage = new Message(text);
        return this.broadcaster.broadcast(newMessage, this.isValid(topic, session));
    }
    // end::onmessage[]

    @OnClose
    onClose(topic: string, username: string,
            session: WebSocketSession): AsyncIterable<Message> {

        const text = `[${username}] Disconnected!`;
        const message = new Message(text);
        return this.broadcaster.broadcast(message, this.isValid(topic, session));
    }

    private isValid(topic: string, session: WebSocketSession): (s: WebSocketSession) => boolean {
        return s => s !== session &&
            topic.toLowerCase() === s.getUriVariables().get("topic", Argument.STRING).orElse(null)?.toLowerCase();
    }
}
