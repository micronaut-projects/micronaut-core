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
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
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
import type { Recorder, Threads } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Controller("/protocol")
export class ProtocolController {
    private served = 0;

    constructor(private readonly threads: Threads, private readonly recorder: Recorder) {
    }

    @Get("/forever")
    @Produces("text/event-stream")
    async *forever(): AsyncIterable<Event<string>> {
        try {
            for (let tick = 1; ; tick++) {
                await new Promise<void>((resolve) => setTimeout(resolve, 5));
                this.recorder.record(`tick ${tick}`);
                yield Event.of(`tick ${tick}`);
            }
        } finally {
            this.recorder.record("stopped");
        }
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
        "micronaut.server.ssl.port"                                : -1,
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
        protocol << PROTOCOLS.keySet()
    }

    @Unroll
    void "over #protocol a stream without an end stops on the server when the client leaves it"() {
        given:
        ApplicationContext context = start(protocol)
        EmbeddedServer server = context.getBean(EmbeddedServer)
        Recorder recorder = context.getBean(Recorder)
        SseClient client = context.createBean(SseClient, server.URL)

        when: "the client takes two events and cancels"
        List<String> events = Flux.from(client.eventStream("/protocol/forever", String)).map { it.data }.take(2).collectList().block(Duration.ofSeconds(20))
        // the server learns of it when it next writes: give it a moment
        long deadline = System.currentTimeMillis() + 10_000
        while (!recorder.recorded().any { it.startsWith("stopped") } && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        List<String> recorded = recorder.recorded()*.replaceAll(/ on .*$/, "")
        Thread.sleep(200)

        then:
        events == ["tick 1", "tick 2"]

        and: "the generator was ended where it stood, so what it holds is released, and it made no tick after that"
        recorded.last() == "stopped"
        recorder.recorded()*.replaceAll(/ on .*$/, "") == recorded
        println "[protocol] ${protocol} forever: ${recorded}"

        cleanup:
        client?.close()
        context?.close()

        where:
        protocol << ["HTTP/1.1", "HTTP/2"]
    }

    void "a stream stops soon after a client closes its connection"() {
        given:
        ApplicationContext context = start("HTTP/1.1")
        EmbeddedServer server = context.getBean(EmbeddedServer)
        Recorder recorder = context.getBean(Recorder)

        when: "a client reads two events and closes the connection, as a browser does when a page ends a request"
        Socket socket = new Socket(server.host, server.port)
        socket.outputStream.write("GET /protocol/forever HTTP/1.1\r\nHost: ${server.host}\r\nAccept: text/event-stream\r\n\r\n".getBytes("UTF-8"))
        socket.outputStream.flush()
        BufferedReader reader = new BufferedReader(new InputStreamReader(socket.inputStream, "UTF-8"))
        List<String> events = []
        while (events.size() < 2) {
            String line = reader.readLine()
            if (line.startsWith("data:")) {
                events << line.substring(5).trim()
            }
        }
        socket.close()
        long deadline = System.currentTimeMillis() + 10_000
        while (!recorder.recorded().any { it.startsWith("stopped") } && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        List<String> recorded = recorder.recorded()*.replaceAll(/ on .*$/, "")
        println "[protocol] closed connection: ${recorded.size() - 1} ticks before the generator stopped"

        then:
        events == ["tick 1", "tick 2"]
        recorded.last() == "stopped"

        and: "within a few events of the close, not after seconds"
        recorded.size() < 40

        cleanup:
        context?.close()
    }

    private ApplicationContext start(String protocol) {
        ApplicationContext context = buildContext(CONTROLLER,
            ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 3] + PROTOCOLS[protocol], true)
        context.registerSingleton(Threads, new Threads())
        context.registerSingleton(Recorder, new Recorder())
        context.getBean(EmbeddedServer).start()
        return context
    }
}
