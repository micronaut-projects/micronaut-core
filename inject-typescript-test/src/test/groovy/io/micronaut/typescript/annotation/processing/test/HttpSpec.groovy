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

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.typescript.annotation.processing.test.fixture.Failing
import io.micronaut.typescript.annotation.processing.test.fixture.Threads

import java.util.concurrent.TimeUnit

/**
 * A controller written in TypeScript, served by the Netty server and called over HTTP.
 */
class HttpSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String CONTROLLER = '''\
import { Consumes, Controller, Get, Post, Body, Header, QueryValue, Produces, Status } from "java:io.micronaut.http.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Greetings {
    private served = 0;

    greet(name: string): string {
        this.served++;
        return `Hello ${name}`;
    }

    count(): int {
        return this.served;
    }
}

@Controller("/greetings")
export class GreetingController {
    constructor(private readonly greetings: Greetings) {
    }

    @Get("/{name}")
    @Produces("text/plain")
    greet(name: string): string {
        return this.greetings.greet(name);
    }

    @Get("/later/{name}")
    @Produces("text/plain")
    async later(name: string, @QueryValue("times") times: int | null): Promise<string> {
        await Promise.resolve();
        return this.greetings.greet(name).repeat(times ?? 1);
    }

    @Get("/named")
    @Produces("text/plain")
    named(@Header("X-Name") name: string | null): string {
        return `${name ?? "nobody"} ${this.greetings.count()}`;
    }

    @Post("/echo")
    @Consumes("text/plain")
    @Produces("text/plain")
    @Status(HttpStatus.CREATED)
    echo(@Body text: string): string {
        return text.toUpperCase();
    }

    @Get("/broken")
    broken(): string {
        throw new Error("no greeting");
    }
}
'''

    void "a controller written in TypeScript answers requests"() {
        given:
        ApplicationContext context = buildContext(CONTROLLER, ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        expect: "a path variable is bound by its name"
        client.retrieve("/greetings/Fred") == "Hello Fred"

        and: "a promise is answered when it settles, and a query value is converted"
        client.retrieve("/greetings/later/Ann?times=2") == "Hello AnnHello Ann"
        client.retrieve("/greetings/later/Ann") == "Hello Ann"

        and: "a header that may be missing"
        client.retrieve(HttpRequest.GET("/greetings/named").header("X-Name", "Zoe")) == "Zoe 3"
        client.retrieve("/greetings/named") == "nobody 3"

        and: "a body and a status"
        HttpResponse<String> created = client.exchange(HttpRequest.POST("/greetings/echo", "quiet").contentType("text/plain"), String)
        created.status() == HttpStatus.CREATED
        created.body() == "QUIET"

        when: "the JavaScript throws"
        client.retrieve("/greetings/broken")

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.INTERNAL_SERVER_ERROR

        cleanup:
        client?.close()
        context?.close()
    }

    void "what the HTTP client returns for one response is awaited"() {
        given: "a class that is given the low-level client, whose methods return a publisher marked as giving one result"
        ApplicationContext context = buildContext(CONTROLLER + '''
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";

@Singleton
export class Caller {
    constructor(@Client("/") private readonly client: HttpClient) {
    }

    async greet(name: string): Promise<string | null> {
        return await this.client.retrieve(`/greetings/${name}`);
    }

    async status(name: string): Promise<int> {
        const response = await this.client.exchange(HttpRequest.GET(`/greetings/${name}`));
        return response!.code();
    }

    async each(name: string): Promise<string> {
        const bodies: string[] = [];
        for await (const body of this.client.retrieve(`/greetings/${name}`)) {
            bodies.push(body);
        }
        return bodies.join(",");
    }

    async broken(): Promise<string> {
        try {
            await this.client.retrieve("/greetings/broken");
            return "answered";
        } catch (e) {
            return (e as Error).message;
        }
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        context.getBean(EmbeddedServer).start()
        def caller = getBean(context, "app.Caller")

        expect: "the body, where a publisher of many items would be the publisher"
        caller.greet("Fred").toCompletableFuture().get(10, TimeUnit.SECONDS) == "Hello Fred"

        and: "the response"
        caller.status("Ann").toCompletableFuture().get(10, TimeUnit.SECONDS) == 200

        and: "it is still a publisher to a loop"
        caller.each("Zoe").toCompletableFuture().get(10, TimeUnit.SECONDS) == "Hello Zoe"

        and: "a response that is an error is thrown where it is awaited"
        caller.broken().toCompletableFuture().get(10, TimeUnit.SECONDS).contains("Internal Server Error")

        cleanup:
        context?.close()
    }

    void "a class of TypeScript is its Java type where a Java method takes any object"() {
        given:
        ApplicationContext context = buildContext('''
import { ArrayList, Objects } from "java:java.util";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";

@Introspected
export class Parcel {
    constructor(readonly label: string) {
    }
}

@Singleton
export class Sender {
    named(): string {
        const listed = new ArrayList<unknown>();
        listed.add(Parcel);
        listed.add([Sender]);
        return [Objects.toString(Parcel), Objects.toString(Sender), Objects.toString(Named), listed.toString()].join("; ");
    }

    // a class without a Java type and a function stay what they are
    others(): string {
        class Local {
        }
        class Extended extends Parcel {
        }
        const odd = function () { return "odd"; };
        odd.prototype = 1;
        return `${Objects.toString(odd).includes("odd")} ${Objects.toString(Extended).includes("class Extended")} ${Objects.toString(Local).includes("class Local")} ${Objects.toString(() => 1).includes("=> 1")}`;
    }
}
''', [:])
        def sender = getBean(context, "app.Sender")

        expect:
        sender.named() == "class app.Parcel; class app.Sender; interface jakarta.inject.Named; [class app.Parcel, [class app.Sender]]"
        sender.others() == "true true true true"

        cleanup:
        context?.close()
    }

    void "a class of TypeScript is its Java type where a Java method takes a class"() {
        given: "a class that asks the client for a body of a data class"
        ApplicationContext context = buildContext('''
import { HttpRequest } from "java:io.micronaut.http";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Argument } from "java:io.micronaut.core.type";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Serdeable
export class Parcel {
    constructor(readonly label: string, readonly weight: int) {
    }
}

@Controller("/parcels")
export class Parcels {
    @Get("/{label}")
    find(label: string): Parcel {
        return new Parcel(label, 3);
    }
}

@Singleton
export class Sender {
    constructor(@Client("/") private readonly client: HttpClient) {
    }

    async retrieved(label: string): Promise<string> {
        const parcel = await this.client.retrieve(HttpRequest.GET(`/parcels/${label}`), Parcel);
        return `${parcel instanceof Parcel} ${parcel!.label} ${parcel!.weight}`;
    }

    async status(label: string): Promise<int> {
        const response = await this.client.exchange(HttpRequest.GET(`/parcels/${label}`), Parcel);
        return response!.code();
    }

    argument(): string {
        return Argument.of(Parcel).getType().getName();
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        CompiledIntrospections.register(context)
        context.getBean(EmbeddedServer).start()
        def sender = getBean(context, "app.Sender")

        expect: "the body is read as the class, and TypeScript is handed an object of it"
        sender.retrieved("books").toCompletableFuture().get(10, TimeUnit.SECONDS) == "true books 3"
        sender.status("books").toCompletableFuture().get(10, TimeUnit.SECONDS) == 200

        and: "an argument of the class names its Java type"
        sender.argument() == "app.Parcel"

        cleanup:
        context?.close()
    }

    void "an error of TypeScript is an exception where Java takes one, and a Java exception that is declared is given as one"() {
        given:
        ApplicationContext context = buildContext('''
import { HttpRequest, HttpResponse } from "java:io.micronaut.http";
import { Controller, Error as OnError, Get } from "java:io.micronaut.http.annotation";
import { IllegalStateException, Throwable } from "java:java.lang";

export class OutOfStock extends Error {
}

@Controller("/stock")
export class Stock {
    @Get("/plain")
    plain(): string {
        throw new Error("no stock");
    }

    @Get("/typed")
    typed(): string {
        throw new OutOfStock("none left");
    }

    @Get("/wrapped")
    wrapped(): string {
        throw new IllegalStateException("closed", new OutOfStock("none left"));
    }

    @OnError({ global: true })
    failed(request: HttpRequest<unknown>, e: Throwable): HttpResponse<string> {
        const cause = e.getCause();
        return HttpResponse.serverError<string>().body(e.getMessage() + (cause ? " because " + cause.getMessage() : ""));
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        def failure = { String path ->
            try {
                client.retrieve(path)
                return "answered"
            } catch (HttpClientResponseException e) {
                return e.response.getBody(String).orElse(null)
            }
        }

        expect: "the handler declares a Throwable and is given one, whatever was thrown"
        failure("/stock/plain").endsWith("no stock")
        failure("/stock/typed") == "none left"

        and: "an error handed to Java as the cause of an exception is the exception of its class"
        failure("/stock/wrapped") == "closed because none left"

        cleanup:
        context?.close()
    }

    void "exceptions cross between Java and TypeScript as the exceptions they are"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Error as OnError, Get, Produces, Status } from "java:io.micronaut.http.annotation";
import { HttpStatus } from "java:io.micronaut.http";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { IllegalStateException } from "java:java.lang";
import type { Failing } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export class OutOfStock extends Error {
    constructor(readonly sku: string) {
        super(`no ${sku} left`);
    }
}

@Controller("/errors")
export class ErrorController {
    constructor(private readonly failing: Failing) {
    }

    @Get("/status")
    @Produces("text/plain")
    status(): string {
        throw new HttpStatusException(HttpStatus.NOT_FOUND, "no such thing");
    }

    @Get("/status-later")
    @Produces("text/plain")
    async statusLater(): Promise<string> {
        await Promise.resolve();
        throw new HttpStatusException(HttpStatus.GONE, "it was here");
    }

    @Get("/caught")
    @Produces("text/plain")
    caught(): string {
        try {
            return this.failing.fail("broken");
        } catch (e) {
            return `${e instanceof Error} ${e instanceof IllegalStateException} ${(e as Error).message}`;
        }
    }

    @Get("/caught-later")
    @Produces("text/plain")
    async caughtLater(): Promise<string> {
        try {
            return await this.failing.failLater("broken later");
        } catch (e) {
            return `${e instanceof Error} ${e instanceof IllegalStateException} ${(e as Error).message}`;
        }
    }

    @Get("/java")
    @Produces("text/plain")
    java(): string {
        return this.failing.fail("conflict");
    }

    @Get("/typescript")
    @Produces("text/plain")
    typescript(): string {
        throw new OutOfStock("widget");
    }

    @Get("/typescript-later")
    @Produces("text/plain")
    async typescriptLater(): Promise<string> {
        await Promise.resolve();
        throw new OutOfStock("gadget");
    }

    @Get("/plain")
    @Produces("text/plain")
    plain(): string {
        throw new Error("no handler knows this one");
    }

    @OnError(OutOfStock)
    @Status(HttpStatus.SERVICE_UNAVAILABLE)
    @Produces("text/plain")
    onOutOfStock(e: OutOfStock): string {
        return `${e instanceof OutOfStock} ${e.sku}: ${e.message}`;
    }

    @OnError(IllegalStateException)
    @Status(HttpStatus.CONFLICT)
    @Produces("text/plain")
    onIllegalState(e: IllegalStateException): string {
        return `handled ${e.getMessage()}`;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        context.registerSingleton(Failing, new Failing())
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        Closure<HttpClientResponseException> failure = { String path ->
            try {
                client.retrieve(path)
                return null
            } catch (HttpClientResponseException e) {
                return e
            }
        }

        expect: "a Java exception TypeScript creates and throws is that exception to the server"
        failure("/errors/status").status == HttpStatus.NOT_FOUND

        and: "so is one thrown after an await"
        failure("/errors/status-later").status == HttpStatus.GONE

        and: "a Java exception is an Error to TypeScript, and an object of its Java class"
        client.retrieve("/errors/caught") == "true true broken"
        client.retrieve("/errors/caught-later") == "true true broken later"

        and: "one that TypeScript does not catch reaches the handler of the controller, which is TypeScript too"
        failure("/errors/java").status == HttpStatus.CONFLICT
        failure("/errors/java").response.getBody(String).get() == "handled conflict"

        and: "an error of a TypeScript class reaches the handler for its class, as the error that was thrown"
        failure("/errors/typescript").status == HttpStatus.SERVICE_UNAVAILABLE
        failure("/errors/typescript").response.getBody(String).get() == "true widget: no widget left"
        failure("/errors/typescript-later").response.getBody(String).get() == "true gadget: no gadget left"

        and: "any other error of TypeScript is an error of the server"
        failure("/errors/plain").status == HttpStatus.INTERNAL_SERVER_ERROR

        cleanup:
        client?.close()
        context?.close()
    }

    void "a declarative client is declared in TypeScript and implemented by the framework"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Get, Post, Body } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";
import type { int } from "micronaut";

@Serdeable
export class Book {
    constructor(readonly title: string, readonly pages: int) {
    }

    label(): string {
        return `${this.title} (${this.pages})`;
    }
}

@Controller("/books")
export class BookController {
    @Get("/{title}")
    find(title: string): Book | null {
        return title === "Dune" ? new Book(title, 412) : null;
    }

    @Post("/")
    save(@Body book: Book): Book {
        return new Book(book.title.toUpperCase(), book.pages);
    }

    @Post("/all")
    saveAll(@Body books: Book[]): Book[] {
        return books.map(book => new Book(book.title.toUpperCase(), book.pages + 1));
    }
}

@Client("/books")
export class BookClient {
    @Get("/{title}")
    find(title: string): Promise<Book | null> {
        return provided();
    }

    @Post("/")
    save(@Body book: Book): Promise<Book> {
        return provided();
    }

    @Post("/all")
    saveAll(@Body books: Book[]): Promise<Book[]> {
        return provided();
    }

    async labelOf(title: string): Promise<string> {
        const book = await this.find(title);
        return book === null ? "unknown" : book.label();
    }
}

@Client("/books")
export abstract class StrictBookClient {
    // @ts-expect-error: TypeScript takes no decorator on an abstract method
    @Get("/{title}")
    abstract find(title: string): Promise<Book | null>;
}

@Singleton
export class Reader {
    constructor(private readonly client: BookClient, private readonly strict: StrictBookClient) {
    }

    async describe(title: string): Promise<string> {
        const book = await this.client.find(title);
        return book === null ? "unknown" : `${book instanceof Book} ${book.label()}`;
    }

    async describeStrictly(title: string): Promise<string> {
        const book = await this.strict.find(title);
        return book === null ? "unknown" : `${book instanceof Book} ${book.label()}`;
    }

    async publish(title: string, pages: int): Promise<string> {
        return (await this.client.save(new Book(title, pages))).label();
    }

    label(title: string): Promise<string> {
        return this.client.labelOf(title);
    }

    async publishAll(): Promise<string> {
        const saved = await this.client.saveAll([new Book("Dune", 412), new Book("Emma", 474)]);
        return saved.map(book => `${book instanceof Book} ${book.label()}`).join(", ");
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        CompiledIntrospections.register(context)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        def reader = getBean(context, "app.Reader")
        Closure<Object> after = { stage -> stage.toCompletableFuture().get(5, TimeUnit.SECONDS) }

        when: "Java calls the client"
        def book = after(getBean(context, "app.BookClient").find("Dune"))

        then: "the framework implemented the method, and the answer is the data class"
        server.running
        book.class.name == "app.Book"
        book.title == "Dune"
        book.pages == 412

        and: "TypeScript calls the client it is given, and what comes back is an object of its class"
        after(reader.describe("Dune")) == "true Dune (412)"

        and: "with a body, which the client sends as JSON"
        after(reader.publish("Emma", 474)) == "EMMA (474)"

        and: "a list of data is sent as copies, and what comes back is a list of objects of the class"
        after(reader.publishAll()) == "true DUNE (413), true EMMA (475)"

        and: "a method the class writes itself calls one the framework implements"
        after(reader.label("Dune")) == "Dune (412)"

        and: "a method declared abstract, with the compiler told to expect its complaint, is the same to the build"
        after(reader.describeStrictly("Dune")) == "true Dune (412)"

        cleanup:
        context?.close()
    }

    void "with a worker group of its own the server still serves TypeScript on the loops of its requests"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import type { Threads } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller("/workers")
export class WorkerController {
    constructor(private readonly threads: Threads) {
    }

    @Get("/thread")
    @Produces("text/plain")
    thread(): string {
        return this.threads.current();
    }
}
''', ["micronaut.server.port": -1,
      "micronaut.netty.event-loops.requests.num-threads": 3,
      "micronaut.server.netty.worker.event-loop-group": "requests"], true)
        context.registerSingleton(Threads, new Threads())
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        expect: "a JavaScript context for each loop of that group, and the route runs on one of them"
        eventLoops(context).size() == 3
        client.retrieve("/workers/thread").startsWith("requests-")

        cleanup:
        client?.close()
        context?.close()
    }

    void "a request is answered by the JavaScript of the event loop it arrived on"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import type { Threads } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller("/loops")
export class LoopController {
    private served = 0;

    constructor(private readonly threads: Threads) {
    }

    @Get("/hit")
    @Produces("text/plain")
    hit(): string {
        return `${this.threads.current()} ${++this.served}`;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 2], true)
        context.registerSingleton(Threads, new Threads())
        EmbeddedServer server = context.getBean(EmbeddedServer).start()

        when: "each client keeps one connection, which one event loop serves"
        Map<String, List<Integer>> counts = [:].withDefault { [] }
        (1..4).each {
            BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
            try {
                3.times {
                    String[] answer = client.retrieve("/loops/hit").split(" ")
                    counts[answer[0]] << (answer[1] as int)
                }
            } finally {
                client.close()
            }
        }

        then: "the JavaScript ran on the threads of the server, without changing threads"
        counts.keySet().every { String thread -> thread.startsWith("default-nioEventLoopGroup") }
        counts.size() <= 2

        and: "each loop counted the requests it served, in its own object"
        counts.values().every { List<Integer> seen -> seen == (1..seen.size()).toList() }
        counts.values().sum { List<Integer> seen -> seen.size() } == 12

        cleanup:
        context?.close()
    }
}
