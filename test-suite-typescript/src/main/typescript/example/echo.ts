import { OnMessage, ServerWebSocket } from "java:io.micronaut.websocket.annotation";
import { WebSocketSession } from "java:io.micronaut.websocket";

// A WebSocket that sends back what it is sent, to a page that opens it with the client for the browser
@ServerWebSocket("/example/echo/{name}")
export class EchoWebSocket {
    @OnMessage
    onMessage(name: string, message: string, session: WebSocketSession): void {
        session.sendAsync(`${name}: ${message}`);
    }
}
