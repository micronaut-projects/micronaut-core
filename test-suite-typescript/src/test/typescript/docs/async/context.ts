import { Requires } from "java:io.micronaut.context.annotation";
import { MediaType } from "java:io.micronaut.http";
import { Controller, Get, QueryValue } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { ServerRequestContext } from "java:io.micronaut.http.context";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { Inject } from "java:jakarta.inject";
import { Greetings } from "./later";

// The name that the request of the calling thread was sent with
function caller(): string {
    const request = ServerRequestContext.currentRequest().orElse(null);
    return request?.getParameters().getFirst("name").orElse(null) ?? "nobody";
}

@Requires({ property: "spec.name", value: "AsyncTest" })
@Controller("/callers")
export class CallerController {
    @Inject
    @Client("/")
    private client!: HttpClient;

    constructor(private readonly greetings: Greetings, private readonly server: EmbeddedServer) {
    }

    // tag::context[]
    @Get({ value: "/greeted", produces: MediaType.TEXT_PLAIN })
    async greeted(): Promise<string> {
        const greeting = await this.client.retrieve("/greetings/later/sam"); // <1>
        const request = ServerRequestContext.currentRequest().orElseThrow(); // <2>
        return greeting + " from " + request.getParameters().getFirst("name").orElse("nobody");
    }
    // end::context[]

    // tag::shared[]
    private pending: Promise<string> | null = null; // <1>

    @Get({ value: "/shared", produces: MediaType.TEXT_PLAIN })
    async shared(): Promise<string> {
        this.pending ??= this.load(); // <2>
        const greeting = await this.pending; // <3>
        const request = ServerRequestContext.currentRequest().orElseThrow(); // <4>
        return greeting + " from " + request.getParameters().getFirst("name").orElse("nobody");
    }
    // end::shared[]

    // What is loaded once for every request that asks while it loads
    private async load(): Promise<string> {
        try {
            await new Promise((resolve) => setTimeout(resolve, 40));
            return "HELLO";
        } finally {
            this.pending = null;
        }
    }

    // Who the request is from, as the method finds it at the start and after each thing it waits for
    @Get({ value: "/seen", produces: MediaType.TEXT_PLAIN })
    async seen(@QueryValue name: string): Promise<string> {
        const seen = [caller()];
        await this.greetings.find(name);
        seen.push(caller());
        await new Promise((resolve) => setTimeout(resolve, 1 + name.length % 4));
        seen.push(caller());
        await this.client.retrieve("/greetings/later/" + name);
        seen.push(caller());
        const response = await fetch(this.server.getURL() + "/greetings/later/" + name);
        seen.push(caller());
        await response.text();
        seen.push(caller());
        return seen.join(" ");
    }
}
