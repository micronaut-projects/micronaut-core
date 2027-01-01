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
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.util.context.Context
import spock.lang.PendingFeature

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

/**
 * Methods that implement Java methods returning publishers and futures, and the Reactor context of who subscribes.
 */
class ReactiveMethodSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String FINDER = '''
package reactive;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public interface ReactiveFinder {
    Mono<String> find(String id);

    Flux<String> findAll();

    Publisher<String> findPublisher();

    CompletableFuture<String> findFuture(String id);

    CompletionStage<String> findStage(String id);
}
'''

    private static final String SERVICE = '''
package reactive;

import io.micronaut.core.async.annotation.SingleResult;
import jakarta.inject.Singleton;
import java.util.function.Function;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Singleton
public class ContextualService {
    @SingleResult
    public Mono<String> value() {
        return Mono.deferContextual(context -> Mono.just(context.getOrDefault("tx", "none")));
    }

    public Mono<String> mono(String value) {
        return Mono.just(value);
    }

    public Flux<String> flux() {
        return Flux.just("a", "b");
    }
}
'''

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    void "a class implements methods that return publishers and futures with what a Java object returns"() {
        given:
        java(FINDER, SERVICE)
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { ContextualService, ReactiveFinder } from "java:reactive";
import type { JavaFuture, JavaPublisher, JavaSinglePublisher } from "micronaut";
import { CompletableFuture } from "java:java.util.concurrent";

@Singleton
export class Finder implements ReactiveFinder {
    constructor(private readonly service: ContextualService) {
    }

    find(id: string): JavaSinglePublisher<string> {
        return this.service.mono(id);
    }

    findAll(): JavaPublisher<string> {
        return this.service.flux();
    }

    findPublisher(): JavaPublisher<string> {
        return this.service.flux();
    }

    findFuture(id: string): CompletableFuture<string> {
        return CompletableFuture.completedFuture(id) as CompletableFuture<string>;
    }

    findStage(id: string): JavaFuture<string> {
        return CompletableFuture.completedFuture(id);
    }
}

@Singleton
export class Caller {
    constructor(private readonly finder: ReactiveFinder) {
    }

    async call(): Promise<string> {
        return `${await this.finder.find("from TypeScript")}`;
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect:
        finder.find("x") instanceof Mono
        finder.find("x").block() == "x"
        finder.findAll() instanceof Flux
        finder.findAll().collectList().block() == ["a", "b"]
        Flux.from(finder.findPublisher()).collectList().block() == ["a", "b"]
        finder.findFuture("f") instanceof CompletableFuture
        finder.findFuture("f").get() == "f"
        finder.findStage("s") instanceof CompletionStage
        await(finder.findStage("s")) == "s"
        await(getBean(context, "app.Caller").call()) == "from TypeScript"

        cleanup:
        context.close()
    }

    void "an async method implements a method that returns a future or a publisher of one result"() {
        given:
        java('''
package reactive;

import io.micronaut.core.async.annotation.SingleResult;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.reactivestreams.Publisher;

public interface AsyncFinder<T> {
    @SingleResult
    Publisher<String> find(T id);

    @SingleResult
    Publisher<String> fail(String id);

    CompletableFuture<String> findFuture(String id);

    CompletionStage<String> findStage(String id);

    interface Named extends AsyncFinder<String> {
        @Override
        Publisher<String> find(String id);

        default String name() {
            return "named";
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { AsyncFinder } from "java:reactive";

@Singleton
export class Finder implements AsyncFinder.Required<string> {
    async find(id: string): Promise<string | null> {
        return id === "none" ? null : id;
    }

    async fail(id: string): Promise<string> {
        throw new Error(`no ${id}`);
    }

    async findFuture(id: string): Promise<string> {
        return id;
    }

    async findStage(id: string): Promise<string> {
        return id;
    }
}

@Singleton
export class NamedFinder implements AsyncFinder.Named.Required {
    async find(id: string): Promise<string> {
        return id;
    }

    async fail(id: string): Promise<string> {
        return id;
    }

    async findFuture(id: string): Promise<string> {
        return id;
    }

    async findStage(id: string): Promise<string> {
        return id;
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect:
        Flux.from(finder.find("x")).collectList().block() == ["x"]
        Flux.from(finder.find("none")).collectList().block() == []
        finder.findFuture("f").get(10, TimeUnit.SECONDS) == "f"
        await(finder.findStage("s")) == "s"
        Mono.from(getBean(context, "app.NamedFinder").find("y")).block() == "y"

        when:
        Mono.from(finder.fail("x")).block()

        then:
        def e = thrown(Exception)
        e.message.contains("no x")

        cleanup:
        context.close()
    }

    void "a class that extends a Java class makes the Mono and the Flux that its methods return"() {
        given:
        java('''
package reactive;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

public abstract class ReactiveBase {
    public Mono<String> find(String id) {
        return find(Mono.just(id));
    }

    public Mono<String> find(Mono<String> id) {
        return Mono.error(new UnsupportedOperationException());
    }

    public abstract Flux<String> findAll();
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { ReactiveBase } from "java:reactive";
import { Flux, Mono, Mono as ReactorMono } from "java:reactor.core.publisher";
import type { JavaPublisher, JavaSinglePublisher } from "micronaut";

@Singleton
export class Finder extends ReactiveBase {
    override find(id: string | JavaSinglePublisher<string>): JavaSinglePublisher<string> {
        return Mono.fromCompletionStage(async () => {
            const found = typeof id === "string" ? id : await id;
            if (found === "none") {
                throw new Error("no such id");
            }
            return `found ${found}`;
        });
    }

    override findAll(): JavaPublisher<string> {
        return Flux.just("a", "b");
    }

    async awaited(): Promise<string> {
        return `${await Mono.just("c")}`;
    }

    async given(value: Mono<string>): Promise<string> {
        return `given ${await value}`;
    }

    async renamed(value: ReactorMono<string> | null): Promise<string> {
        return `renamed ${await value}`;
    }

    async returned(): Promise<string | null> {
        return Mono.just("d");
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect:
        finder.find("x").block(Duration.ofSeconds(10)) == "found x"
        finder.findAll().collectList().block() == ["a", "b"]
        await(finder.awaited()) == "c"
        await(finder.returned()) == "d"
        await(finder.given(Mono.just("e"))) == "given e"
        await(finder.renamed(Mono.just("f"))) == "renamed f"

        when:
        finder.find("none").block(Duration.ofSeconds(10))

        then:
        def e = thrown(Exception)
        e.message.contains("no such id")

        cleanup:
        context.close()
    }

    void "a publisher that is a collection of Java is iterated as a publisher"() {
        given: "the publisher of such a sink is the queue that keeps what was emitted"
        java('''
package reactive;

import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

@Singleton
public class QueuedService {
    public Flux<String> queued() {
        Sinks.Many<String> sink = Sinks.many().unicast().onBackpressureBuffer();
        sink.tryEmitNext("a");
        sink.tryEmitNext("b");
        sink.tryEmitComplete();
        return sink.asFlux();
    }

    public java.util.Queue<String> plain() {
        return new java.util.ArrayDeque<>(java.util.List.of("c", "d"));
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { QueuedService } from "java:reactive";

@Singleton
export class Reader {
    constructor(private readonly service: QueuedService) {
    }

    async read(): Promise<string[]> {
        const seen: string[] = [];
        for await (const item of this.service.queued()) {
            seen.push(item);
        }
        for (const item of this.service.plain()) {
            seen.push(item);
        }
        return seen;
    }
}
''')
        def service = context.getBean(context.classLoader.loadClass("reactive.QueuedService"))

        expect:
        service.queued() instanceof Collection
        await(getBean(context, "app.Reader").read()) == ["a", "b", "c", "d"]

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "the declarations do not accept a promise or an async generator for a Mono or a Flux that a Java interface returns")
    void "a class implements methods that return publishers and futures with async methods and generators"() {
        given:
        java(FINDER)
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { ReactiveFinder } from "java:reactive";

@Singleton
export class Finder implements ReactiveFinder {
    async find(id: string): Promise<string> {
        return id;
    }

    async *findAll(): AsyncGenerator<string> {
        yield "a";
        yield "b";
    }

    async *findPublisher(): AsyncGenerator<string> {
        yield "p";
    }

    async findFuture(id: string): Promise<string> {
        return id;
    }

    async findStage(id: string): Promise<string> {
        return id;
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect:
        finder.find("x").block() == "x"
        finder.findAll().collectList().block() == ["a", "b"]
        Flux.from(finder.findPublisher()).collectList().block() == ["p"]
        finder.findFuture("f").get() == "f"
        await(finder.findStage("s")) == "s"

        cleanup:
        context.close()
    }

    void "the Reactor context of the subscriber reaches the publisher a method returns, and one an async method awaits has none"() {
        given:
        java(SERVICE)
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import type { ContextualService } from "java:reactive";
import type { JavaSinglePublisher } from "micronaut";

@Singleton
export class Finder {
    constructor(private readonly service: ContextualService) {
    }

    direct(): JavaSinglePublisher<string> {
        return this.service.value();
    }

    async awaited(): Promise<string> {
        return `${await this.service.value()}`;
    }

    async *generated(): AsyncGenerator<string> {
        yield `${await this.service.value()}`;
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect:
        Mono.from(finder.direct()).contextWrite(Context.of("tx", "T1")).block() == "T1"
        Mono.from(finder.direct()).block() == "none"

        and: "a promise and a generator are started by TypeScript, whose subscription has no context: the guide says so"
        await(finder.awaited()) == "none"
        Mono.from(finder.generated()).contextWrite(Context.of("tx", "T1")).block() == "none"

        cleanup:
        context.close()
    }
}
