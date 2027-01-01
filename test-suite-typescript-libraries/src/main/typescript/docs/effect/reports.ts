// tag::imports[]
import { AsyncLocalStorage } from "node:async_hooks";
// end::imports[]
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { ServerRequestContext } from "java:io.micronaut.http.context";
import { Singleton } from "java:jakarta.inject";
import { Effect, Semaphore } from "effect";

/** A bean that asks for the request it is called for, as one that asks who is signed in or joins a transaction does. */
@Singleton
export class Archive {
    async write(name: string): Promise<string> {
        await new Promise((resolve) => setTimeout(resolve, 1));
        const path = ServerRequestContext.currentRequest().map((request) => request.getPath()).orElse("no request");
        return `${name} for ${path}`;
    }
}

// tag::context[]
const reports = Semaphore.makeUnsafe(2); // <1>

@Controller("/reports")
export class ReportController {
    constructor(private readonly archive: Archive) {}

    @Get("/{name}")
    async create(name: string): Promise<string> {
        const within = AsyncLocalStorage.snapshot(); // <2>
        const write = Effect.promise(() => within(() => this.archive.write(name))); // <3>
        return Effect.runPromise(reports.withPermits(1)(write));
    }
}
// end::context[]
