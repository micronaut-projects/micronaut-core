/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.http.browser.BrowserClientVisitor
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * The client for the browser that is written from controllers and WebSockets written in TypeScript. That a page calls
 * an application with it is what BrowserClientTest of the guide shows.
 */
class BrowserClientSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Body, Consumes, Controller, Delete, Get, Header, Post, Produces, Put, QueryValue, Status } from "java:io.micronaut.http.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import type { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import type { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import type { bytes, int, JavaOptional } from "micronaut";
'''

    private static final String CONTROLLER = IMPORTS + '''
export type Format = "hard-back" | "paperback";

export enum Level {
    Low = "low",
    VeryHigh = "very-high"
}

export interface Author {
    name: string;
    born: string | null;
}

@Introspected
export class Book {
    constructor(readonly title: string, readonly pages: int, readonly author: Author, readonly tags: string[], readonly format: Format,
                readonly level: Level, readonly rating: number | null) {
    }
}

@Controller("/books")
export class BookController {
    @Get("/{title}")
    find(title: string): Book | null {
        return null;
    }

    @Get("/search{?query,page}")
    search(query: string | null, page: int | null): Book[] {
        return [];
    }

    @Get("/by-author")
    async byAuthor(@QueryValue("author-name") author: string, request: HttpRequest<any>, @Header("X-Trace") trace: string): Promise<Book[]> {
        return [];
    }

    @Post
    save(@Body book: Book): Book {
        return book;
    }

    @Put("/{title}/rating")
    rate(title: string, rating: number, comment: string): HttpResponse<Book> {
        return null!;
    }

    @Delete("/{title}")
    @Status(HttpStatus.NO_CONTENT)
    remove(title: string): void {
    }

    @Get("/{title}/label")
    @Produces("text/plain")
    label(title: string): string {
        return title;
    }

    @Get("/stats")
    stats(): Record<string, int> {
        return {};
    }

    @Get({ value: "/ticks", produces: "text/event-stream" })
    async *ticks(): AsyncIterable<string> {
        yield "tick";
    }

    @Post("/upload")
    @Consumes("multipart/form-data")
    upload(title: string, cover: CompletedFileUpload): string {
        return title;
    }
}
'''

    // the controller after a change: a property of the book has another name, and a book is found by a number
    private static final String CHANGED = IMPORTS + '''
export interface Author {
    name: string;
    born: string | null;
}

@Introspected
export class Book {
    constructor(readonly title: string, readonly pageCount: int, readonly author: Author) {
    }
}

@Controller("/books")
export class BookController {
    @Get("/{id}")
    find(id: int): Book | null {
        return null;
    }
}
'''

    private static final String PAGE = '''
import { book, configure, HttpError, type Book } from "./server";

configure({ baseUrl: "https://example.com" });

export async function title(name: string): Promise<string> {
    const found: Book | null = await book.find(name);
    return found === null ? "none" : `${found.title} (${found.pages}) by ${found.author.name}`;
}

export async function failed(): Promise<number> {
    try {
        await book.stats();
        return 0;
    } catch (e) {
        return e instanceof HttpError ? e.status : -1;
    }
}
'''

    @TempDir
    Path directory

    private String client(String source) {
        return new String(buildOutput("books", source)[BrowserClientVisitor.RESOURCE])
    }

    void "a function is written for each route, and a type for each type of the sources a route names"() {
        when:
        String client = client(CONTROLLER)

        then: "a class of data and a shape are interfaces, and a union and an enum are their values"
        client.contains('''\
export interface Author {
    name: string;
    born: string | null;
}
''')
        client.contains('''\
export interface Book {
    title: string;
    pages: number;
    author: Author;
    tags: string[];
    format: Format;
    level: Level;
    rating: number | null;
}
''')
        client.contains('export type Format = "hard-back" | "paperback";')
        client.contains('export type Level = "low" | "very-high";')

        and: "the routes are functions of an object"
        client.contains("export const book = {")
        client.contains('''\
    find(title: string, options?: CallOptions): Promise<Book | null> {
        return request("GET", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "json", true, options);
    }''')
        client.contains('''\
    search(query: string | null, page: number | null, options?: CallOptions): Promise<Book[]> {
        return request("GET", `/books/search`, { query, page }, undefined, "json", false, options);
    }''')
        client.contains('''\
    byAuthor(author: string, options?: CallOptions): Promise<Book[]> {
        return request("GET", `/books/by-author`, { "author-name": author }, undefined, "json", false, options);
    }''')
        client.contains('''\
    save(book: Book, options?: CallOptions): Promise<Book> {
        return request("POST", `/books`, undefined, book, "json", false, options);
    }''')
        client.contains('''\
    rate(title: string, rating: number, comment: string, options?: CallOptions): Promise<Book> {
        return request("PUT", `/books/${encodeURIComponent(String(title))}/rating`, undefined, { rating, comment }, "json", false, options);
    }''')
        client.contains('''\
    remove(title: string, options?: CallOptions): Promise<void> {
        return request("DELETE", `/books/${encodeURIComponent(String(title))}`, undefined, undefined, "none", false, options);
    }''')
        client.contains('''\
    label(title: string, options?: CallOptions): Promise<string> {
        return request("GET", `/books/${encodeURIComponent(String(title))}/label`, undefined, undefined, "text", false, options);
    }''')
        client.contains("    stats(options?: CallOptions): Promise<Record<string, number>> {")
        client.contains('''\
    ticks(options?: EventOptions): AsyncGenerator<ServerEvent<string>, void, undefined> {
        return events("GET", `/books/ticks`, undefined, undefined, "text", options);
    }''')
        client.contains('''\
    upload(title: string, cover: Blob, options?: CallOptions): Promise<string> {
        return request("POST", `/books/upload`, undefined, multipart({ title, cover }), "text", false, options);
    }''')
    }

    void "a WebSocket is a function that opens it, and a generic class is named with what it is used with"() {
        when:
        String client = client(IMPORTS + '''
import { OnMessage, OnOpen, ServerWebSocket } from "java:io.micronaut.websocket.annotation";
import type { WebSocketSession } from "java:io.micronaut.websocket";

@Introspected
export class Said {
    constructor(readonly text: string) {
    }
}

@Introspected
export class Page<T> {
    constructor(readonly items: T[], readonly first: T | null) {
    }
}

@Controller("/pages")
export class PageController {
    @Get("/titles")
    titles(): Page<string> {
        return null!;
    }

    @Get("/said")
    said(): Page<Said> {
        return null!;
    }
}

@ServerWebSocket("/chat/{topic}/{user}")
export class ChatServerWebSocket {
    @OnOpen
    open(topic: string, user: string, session: WebSocketSession): void {
    }

    @OnMessage
    message(topic: string, said: Said, session: WebSocketSession): void {
    }
}
''')

        then:
        client.contains('''\
export const chat = {
    /** WebSocket /chat/{topic}/{user} */
    connect(topic: string, user: string): Socket<Said> {
        return connect(`/chat/${encodeURIComponent(topic)}/${encodeURIComponent(user)}`);
    }
};
''')
        client.contains('''\
export interface Page<T> {
    items: T[];
    first: T | null;
}
''')
        client.contains("titles(options?: CallOptions): Promise<Page<string>> {")
        client.contains("said(options?: CallOptions): Promise<Page<Said>> {")
    }

    void "the client is also written to the directory an option names, and an option says how properties are named"() {
        given:
        processorOptions([(BrowserClientVisitor.DIRECTORY_OPTION): directory.resolve("frontend/src").toString(), (BrowserClientVisitor.NAMING_OPTION): "SNAKE_CASE"])

        when:
        client(CHANGED)

        then:
        Files.readString(directory.resolve("frontend/src/server.ts")).contains("export const book = {")
        Files.readString(directory.resolve("frontend/src/server.ts")).contains("    page_count: number;")
    }

    void "a page compiles against the client, and no longer does when the controller changes under it"() {
        given:
        Files.writeString(directory.resolve("tsconfig.json"), '''
{ "compilerOptions": { "target": "es2023", "module": "esnext", "moduleResolution": "bundler", "strict": true,
  "noEmit": true, "lib": ["es2023", "dom"], "types": [] }, "include": ["*.ts"] }
''')
        Files.writeString(directory.resolve("page.ts"), PAGE)

        when:
        Files.writeString(directory.resolve("server.ts"), client(CONTROLLER))

        then:
        compilePage() == []

        when: "a property is renamed, a parameter has another type, and a route is gone"
        Files.writeString(directory.resolve("server.ts"), client(CHANGED))
        List<String> errors = compilePage()

        then:
        errors.size() == 3
        errors.any { it.contains("page.ts(7,") && it.contains("Argument of type 'string' is not assignable to parameter of type 'number'") }
        errors.any { it.contains("page.ts(8,") && it.contains("Property 'pages' does not exist on type 'Book'") }
        errors.any { it.contains("page.ts(13,") && it.contains("Property 'stats' does not exist") }
    }

    private List<String> compilePage() {
        Process process = new ProcessBuilder(System.getProperty("micronaut.typescript.tsc"), "-p", directory.toString(), "--pretty", "false")
            .redirectErrorStream(true)
            .start()
        String output = process.inputStream.text
        process.waitFor()
        return output.readLines().findAll { it.contains("error TS") }
    }
}
