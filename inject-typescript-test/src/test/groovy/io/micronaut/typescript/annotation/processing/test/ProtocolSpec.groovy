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
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.sse.SseClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.typescript.annotation.processing.test.fixture.Threads
import reactor.core.publisher.Flux
import spock.lang.Unroll

import java.time.Duration

/**
 * A controller written in TypeScript under each version of HTTP, and one that publishes server-sent events. Under
 * every version a request is to reach TypeScript on the event loop of its connection, in the context of that loop,
 * without being carried to another.
 */
class ProtocolSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String CONTROLLER = '''\
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { Event } from "java:io.micronaut.http.sse";
import type { Threads } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller("/protocol")
export class ProtocolController {
    private served = 0;

    constructor(private readonly threads: Threads) {
    }

    @Get("/hit")
    @Produces("text/plain")
    hit(): string {
        return `${this.threads.current()} ${++this.served}`;
    }

    @Get("/later")
    @Produces("text/plain")
    async later(): Promise<string> {
        const before = this.threads.current();
        await new Promise<void>((resolve) => setTimeout(resolve, 5));
        return `${before === this.threads.current()} ${++this.served}`;
    }

    @Get("/events")
    @Produces("text/event-stream")
    async *events(): AsyncIterable<Event<string>> {
        for (const number of [1, 2, 3]) {
            await new Promise<void>((resolve) => setTimeout(resolve, 5));
            // an item has to be an Event: Micronaut writes a plain string as it is, in Java too
            yield Event.of(`event ${number} on ${this.threads.current()}`).name("tick");
        }
    }
}
'''

    private static final Map<String, Object> TLS = [
        "micronaut.server.ssl.enabled"                             : true,
        "micronaut.server.ssl.build-self-signed"                   : true,
        "micronaut.http.client.ssl.insecure-trust-all-certificates": true
    ]

    private static final Map<String, Map<String, Object>> PROTOCOLS = [
        "HTTP/1.1": [:],
        "HTTP/2"  : TLS + ["micronaut.server.http-version": "2.0", "micronaut.http.client.alpn-modes": "h2"],
        "HTTP/3"  : TLS + ["micronaut.server.netty.listeners.http3.family": "QUIC", "micronaut.http.client.alpn-modes": "h3"]
    ]

    @Unroll
    void "over #protocol a request is answered by the JavaScript of the event loop of its connection"() {
        given:
        ApplicationContext context = start(protocol)
        EmbeddedServer server = context.getBean(EmbeddedServer)

        when: "one client keeps one connection, and asks six times, twice for a result that arrives later"
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        List<String> answers = []
        4.times { answers << client.retrieve("/protocol/hit") }
        List<String> later = []
        2.times { later << client.retrieve("/protocol/later") }
        println "[protocol] ${protocol}: ${answers} ${later}"

        then: "every answer came from one thread, and from the one JavaScript object of that loop, which counted them"
        answers*.split(" ")*.getAt(0).unique().size() == 1
        answers*.split(" ")*.getAt(1) == ["1", "2", "3", "4"]

        and: "a method that waits for a timer goes on where it started"
        later == ["true 5", "true 6"]

        cleanup:
        client?.close()
        context?.close()

        where:
        protocol << PROTOCOLS.keySet()
    }

    @Unroll
    void "over #protocol an async generator is published as server-sent events"() {
        given:
        ApplicationContext context = start(protocol)
        EmbeddedServer server = context.getBean(EmbeddedServer)
        SseClient client = context.createBean(SseClient, server.URL)

        when:
        List<String> events = Flux.from(client.eventStream("/protocol/events", String)).map { "${it.name}: ${it.data}".toString() }.collectList().block(Duration.ofSeconds(20))
        println "[protocol] ${protocol} events: ${events}"

        then: "each item the generator yields is an event, in order, all from the loop that serves the response"
        events*.replaceAll(/ on .*$/, "") == ["tick: event 1", "tick: event 2", "tick: event 3"]
        events*.replaceAll(/^.* on /, "").unique().size() == 1

        cleanup:
        client?.close()
        context?.close()

        where:
        protocol << ["HTTP/1.1", "HTTP/2"]
    }

    private ApplicationContext start(String protocol) {
        ApplicationContext context = buildContext(CONTROLLER,
            ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 3] + PROTOCOLS[protocol], true)
        context.registerSingleton(Threads, new Threads())
        context.getBean(EmbeddedServer).start()
        return context
    }
}
