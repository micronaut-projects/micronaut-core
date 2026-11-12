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
