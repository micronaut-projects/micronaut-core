import { Body, Consumes, Controller, Get, Header, Post, Produces } from "java:io.micronaut.http.annotation";
import type { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import type { Event as JavaEvent } from "java:io.micronaut.http.sse";
import { Event } from "java:io.micronaut.http.sse";
import type { bytes, int } from "micronaut";
import { Book } from "../docs/books";

// Routes of every kind the client for the browser knows beside JSON: a form, a form with files, text, bytes, a stream
// of JSON, and what one call is given beside its parameters.
@Controller("/letters")
export class LettersController {
    @Post("/form")
    @Consumes("application/x-www-form-urlencoded")
    @Produces("text/plain")
    form(name: string, times: int): string {
        return name.repeat(times);
    }

    @Post("/upload")
    @Consumes("multipart/form-data")
    @Produces("text/plain")
    upload(title: string, cover: CompletedFileUpload): string {
        return `${title}: ${cover.getFilename()} ${new TextDecoder().decode(new Uint8Array(cover.getBytes()))}`;
    }

    @Post("/shout")
    @Consumes("text/plain")
    @Produces("text/plain")
    shout(@Body text: string): string {
        return text.toUpperCase();
    }

    @Post("/reverse")
    @Consumes("application/octet-stream")
    @Produces("application/octet-stream")
    reverse(@Body given: bytes): bytes {
        return new Uint8Array(given).reverse();
    }

    @Get("/books")
    @Produces("application/x-json-stream")
    async *books(): AsyncIterable<Book> {
        for (const book of [new Book("Dune {1}", 412), new Book("\"Emma\" [2]", 474)]) {
            await new Promise<void>((resolve) => setTimeout(resolve, 2));
            yield book;
        }
    }

    @Get("/traced")
    @Produces("text/plain")
    traced(@Header("X-Trace") trace: string | null): string {
        return trace ?? "none";
    }

    @Get("/slow")
    @Produces("text/plain")
    async slow(): Promise<string> {
        await new Promise<void>((resolve) => setTimeout(resolve, 3000));
        return "late";
    }

    @Get("/numbered")
    @Produces("text/event-stream")
    async *numbered(@Header("Last-Event-ID") last: string | null): AsyncIterable<JavaEvent<string>> {
        for (let number = Number(last ?? 0) + 1; number <= 3; number++) {
            await Promise.resolve();
            yield Event.of(`letter ${number}`).id(String(number));
        }
    }
}
