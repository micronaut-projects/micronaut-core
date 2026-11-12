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
