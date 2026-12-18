import { HttpRequest } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { EventEmitter } from "node:events";
import { Buffer } from "node:buffer";

// What the run time offers beside the Java API: fetch, crypto.subtle and modules of Node.js
@Controller("/platform")
export class PlatformController {

    // fetch sends with the HTTP client of the application, here to the application itself
    @Get("/fetched/{title}")
    async fetched(title: string, request: HttpRequest<unknown>): Promise<string> {
        const response = await fetch(`http://${request.getHeaders().get("Host")}/books/${title}`, { headers: { Accept: "application/json" } });
        const book = await response.json() as { title: string, pages: number };
        return `${response.status} ${response.headers.get("Content-Type")} ${book.title} ${book.pages}`;
    }

    // a digest of crypto.subtle, as hexadecimal digits
    @Get("/digest/{text}")
    async digest(text: string): Promise<string> {
        const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
        return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
    }

    // an emitter of node:events tells a listener what a Buffer of node:buffer encodes
    @Get("/node/{text}")
    node(text: string): string {
        const emitter = new EventEmitter();
        const heard: string[] = [];
        emitter.on("encoded", (encoded: string) => heard.push(encoded));
        emitter.once("encoded", (encoded: string) => heard.push(`once ${encoded}`));
        const bytes = Buffer.from(text, "utf8");
        emitter.emit("encoded", bytes.toString("base64"));
        emitter.emit("encoded", bytes.toString("hex"));
        return heard.join(", ");
    }
}
