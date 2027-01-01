import { WebSocket } from "java:java.net.http";
import { CompletableFuture } from "java:java.util.concurrent";
import type { JavaFuture } from "micronaut";

/**
 * The text messages of a connection to a WebSocket route.
 */
// the methods of the listener that this class does not write are the defaults of Java
export interface WebSocketRoutesClient extends WebSocket.Listener {}
export class WebSocketRoutesClient implements WebSocket.Listener.Required {
    private readonly received: string[] = [];
    private readonly waiting: ((message: string) => void)[] = [];
    private text = "";

    onText(webSocket: WebSocket, data: string, last: boolean): JavaFuture<any> {
        this.text += data;
        if (last) {
            const message = this.text;
            this.text = "";
            const waiting = this.waiting.shift();
            if (waiting === undefined) {
                this.received.push(message);
            } else {
                waiting(message);
            }
        }
        webSocket.request(1);
        return CompletableFuture.completedFuture(null);
    }

    next(): Promise<string> {
        const message = this.received.shift();
        if (message !== undefined) {
            return Promise.resolve(message);
        }
        return new Promise((resolve, reject) => {
            const timeout = setTimeout(() => reject(new Error("no message")), 5000);
            this.waiting.push(arrived => {
                clearTimeout(timeout);
                resolve(arrived);
            });
        });
    }
}
