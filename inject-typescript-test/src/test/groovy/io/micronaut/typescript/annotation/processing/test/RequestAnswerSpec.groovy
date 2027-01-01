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
import io.micronaut.http.MediaType
import io.micronaut.http.client.DefaultHttpClientConfiguration
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient

import java.util.function.Supplier

/**
 * What controllers written in TypeScript are asked and answer, a controller that replaces one of Java, sockets, and a
 * second application that runs while the first one does.
 */
class RequestAnswerSpec extends AbstractTypeScriptTypeElementSpec {

    private static final Map<String, Object> SERVER = ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1]

    void "multipart parts, responses, redirects, enums, maps, data and what a controller inherits"() {
        given:
        java('''
package login;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;

@Controller("/generic-login")
public class GenericLoginController<T> {
    @Post
    public String login(T body) {
        return "java";
    }
}
''')
        ApplicationContext context = buildContext('''
import { Replaces } from "java:io.micronaut.context.annotation";
import { HttpResponse, HttpStatus, MediaType } from "java:io.micronaut.http";
import type { MutableHttpResponse } from "java:io.micronaut.http";
import { Body, Controller, Get, Part, Post } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Valid } from "java:jakarta.validation";
import { NotBlank } from "java:jakarta.validation.constraints";
import { GenericLoginController } from "java:login";
import type { int } from "micronaut";

export enum Player {
    WHITE = "w",
    BLACK = "b"
}

@Serdeable
export class Period {
    constructor(readonly temperature: int) {
    }
}

@Serdeable
export class Forecast {
    constructor(readonly periods: Period[]) {
    }
}

@Serdeable
export class Person {
    constructor(@NotBlank readonly name: string) {
    }
}

@Controller("/form")
export class FormController {
    @Post({ value: "/name", consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_PLAIN })
    name(@Part name: string): string {
        return name;
    }

    @Post({ value: "/login", consumes: [MediaType.TEXT_HTML, MediaType.MULTIPART_FORM_DATA], produces: MediaType.TEXT_HTML })
    async login(@Part name: string | null): Promise<MutableHttpResponse<any>> {
        return name ? HttpResponse.status(HttpStatus.SEE_OTHER).header("Location", `/target/${name}`) : HttpResponse.status(HttpStatus.UNAUTHORIZED);
    }

    @Post({ value: "/inferred", consumes: MediaType.APPLICATION_FORM_URLENCODED, produces: MediaType.TEXT_HTML })
    inferred() {
        return HttpResponse.status(HttpStatus.SEE_OTHER).header("Location", "/target");
    }
}

@Replaces(GenericLoginController)
@Controller("/generic-login")
export class ReplacementLoginController {
    @Post({ consumes: MediaType.MULTIPART_FORM_DATA, produces: MediaType.TEXT_HTML })
    login(@Part name: string): string {
        return `replaced ${name}`;
    }
}

@Controller("/game")
export class GameController {
    @Get("/{player}")
    player(player: Player): string {
        return player;
    }
}

@Controller("/json")
export class JsonController {
    @Get("/map/{name}")
    map(name: string): Map<string, string> {
        return new Map([["message", `Hello ${name}`]]);
    }

    @Get("/object/{name}")
    object(name: string): Record<string, string> {
        return { message: `Hello ${name}` };
    }

    @Get("/forecast")
    forecast(): Forecast {
        return new Forecast([new Period(68)]);
    }

    @Get("/response/{name}")
    response(name: string): HttpResponse<Person> {
        return HttpResponse.ok(new Person(name)).header("X-Name", name);
    }

    @Post("/person")
    person(@Valid @Body person: Person): Person {
        return new Person(person.name.toUpperCase());
    }
}

export class BaseController {
    @Get("/base/{name}")
    base(name: string): string {
        return `Base ${name}`;
    }
}

export class ParentController extends BaseController {
    @Get("/parent/{name}")
    parent(name: string): string {
        return `Parent ${name}`;
    }
}

@Controller("/inherited")
export class ChildController extends ParentController {
    @Get("/child/{name}")
    child(name: string): string {
        return `Child ${name}`;
    }
}
''', SERVER, true)
        CompiledIntrospections.register(context)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        HttpClient http = context.createBean(HttpClient, server.URL, new DefaultHttpClientConfiguration(followRedirects: false))
        def client = http.toBlocking()
        def form = { String uri, String name -> HttpRequest.POST(uri, MultipartBody.builder().addPart("name", name).build()).contentType(MediaType.MULTIPART_FORM_DATA_TYPE) }

        def status = { HttpRequest request ->
            try {
                return client.exchange(request, String).code()
            } catch (HttpClientResponseException e) {
                return e.code()
            }
        }

        expect: "multipart"
        client.retrieve(form("/form/name", "sherlock"), String) == "sherlock"
        client.exchange(form("/form/login", "sherlock"), String).with { [it.code(), it.header("Location")] } == [303, "/target/sherlock"]
        client.exchange(HttpRequest.POST("/form/inferred", "").contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE), String)
            .with { [it.code(), it.header("Location")] } == [303, "/target"]
        client.retrieve(form("/generic-login", "x"), String) == "replaced x"
        status(HttpRequest.POST("/generic-login", [a: 1])) == 415

        and: "a constant of an enum"
        client.retrieve("/game/w") == "w"
        client.retrieve("/game/b") == "b"

        and: "JSON"
        client.retrieve("/json/map/John") == '{"message":"Hello John"}'
        client.retrieve("/json/object/John") == '{"message":"Hello John"}'
        client.retrieve("/json/forecast") == '{"periods":[{"temperature":68}]}'
        client.exchange("/json/response/John", String).with { [it.body(), it.header("X-Name")] } == ['{"name":"John"}', "John"]
        client.retrieve(HttpRequest.POST("/json/person", [name: "x"])) == '{"name":"X"}'

        and: "routes of the classes a controller extends"
        ["base", "parent", "child"].every { client.retrieve("/inherited/$it/John") == "${it.capitalize()} John" }
        status(HttpRequest.POST("/json/person", [name: ""])) == 400

        cleanup:
        http?.close()
        context?.close()
    }

    void "a class of a web socket where a Java method takes one"() {
        given:
        ApplicationContext context = buildContext('''
import type { WebSocketSession } from "java:io.micronaut.websocket";
import { ClientWebSocket, OnMessage, OnOpen, ServerWebSocket } from "java:io.micronaut.websocket.annotation";
import { WebSocketClient } from "java:io.micronaut.websocket";
import { OneObject } from "java:io.micronaut.context.typescript";
import { AutoCloseable } from "java:java.lang";
import { Singleton } from "java:jakarta.inject";
import type { JavaPublisher } from "micronaut";

@ServerWebSocket("/echo/{name}")
export class EchoServer {
    @OnOpen
    onOpen(name: string, session: WebSocketSession): void {
        session.sendSync(`welcome ${name}`);
    }

    @OnMessage
    onMessage(name: string, message: string, session: WebSocketSession): void {
        session.sendSync(`${name}: ${message}`);
    }
}

@ClientWebSocket("/echo/{name}")
@OneObject
export abstract class EchoClient implements AutoCloseable {
    private replies: string[] = [];

    @OnOpen
    onOpen(name: string, session: WebSocketSession): void {
    }

    @OnMessage
    onMessage(message: string): void {
        this.replies.push(message);
    }

    all(): string {
        return this.replies.join(", ");
    }

    abstract send(message: string): void;
    abstract close(): void;
}

@Singleton
export class Sockets {
    connect(client: WebSocketClient): JavaPublisher<EchoClient> {
        return client.connect(EchoClient, "/echo/fred");
    }
}
''', SERVER, true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        WebSocketClient sockets = context.createBean(WebSocketClient, server.URL)

        when:
        def client = reactor.core.publisher.Flux.from(getBean(context, "app.Sockets").connect(sockets)).blockFirst()
        client.send("hi")

        then:
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert client.all() == "welcome fred, fred: hi"
        }

        cleanup:
        client?.close()
        sockets?.close()
        context?.close()
    }

    void "an application that runs and closes inside another leaves that one as it was, also where TypeScript starts it"() {
        given:
        ApplicationContext context = buildContext('''
import type { ApplicationContext } from "java:io.micronaut.context";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Supplier } from "java:java.util.function";
import type { int } from "micronaut";

@Introspected
export class Greeting {
    constructor(readonly message: string) {
    }
}

@Singleton
export class Greeter {
    greet(name: string): Greeting {
        return new Greeting(`Hello ${name}`);
    }
}

@Singleton
export class LateGreeter {
    greet(name: string): Greeting {
        return new Greeting(`Late hello ${name}`);
    }
}

@Singleton
@OneObject
export class Counter {
    private count: int = 0;

    increment(): int {
        this.count += 1;
        return this.count;
    }
}

@Singleton
export class NestedRunner {
    constructor(private readonly greeter: Greeter) {
    }

    run(start: Supplier<ApplicationContext>): string {
        const nested = start.get();
        try {
            return `${nested.getBean(Greeter).greet("nested").message} / ${this.greeter.greet("outer").message}`;
        } finally {
            nested.close();
        }
    }
}
''')
        List<ApplicationContext> started = []
        Supplier<ApplicationContext> start = {
            ApplicationContext application = ApplicationContext.builder().classLoader(context.classLoader).environments("test")
                .properties(["micronaut.typescript.event-loops": 1])
                .beanDefinitionsProvider { context.beanDefinitionReferences as List<BeanDefinitionReference> }
                .build().start()
            started << application
            return application
        }
        def counter = getBean(context, "app.Counter")
        def runner = getBean(context, "app.NestedRunner")

        when: "from Java"
        List<Integer> observed = [counter.increment()]
        ApplicationContext nested = start.get()
        observed << counter.increment()
        def inner = nested.getBean(context.classLoader.loadClass("app.Greeter")).greet("nested")
        nested.close()
        observed << counter.increment()

        then:
        observed == [1, 2, 3]
        inner.message == "Hello nested"
        context.running

        when: "from TypeScript, twice"
        def results = (1..2).collect { runner.run(start) }

        then:
        results == ["Hello nested / Hello outer"] * 2
        started.every { !it.running }
        getBean(context, "app.LateGreeter").greet("outer").message == "Late hello outer"
        counter.increment() == 4

        cleanup:
        started.each { it.close() }
        context.close()
    }
}
