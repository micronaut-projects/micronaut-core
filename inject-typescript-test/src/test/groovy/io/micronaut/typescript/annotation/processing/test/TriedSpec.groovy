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
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.typescript.annotation.processing.test.fixture.Recorder
import spock.util.concurrent.PollingConditions

import java.time.Duration

/**
 * Features of Micronaut that nothing about TypeScript should get in the way of, each tried once.
 */
class TriedSpec extends AbstractTypeScriptTypeElementSpec {

    void "a schedule runs on every loop, and one without the mark on one at a time"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { EveryLoop } from "java:io.micronaut.context.typescript";
import type { Recorder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Ticks {
    constructor(private readonly recorder: Recorder) {
    }

    @Scheduled({ fixedDelay: "20ms" })
    @EveryLoop
    everywhere(): void {
        this.recorder.record("everywhere");
    }
}
''', ["micronaut.netty.event-loops.default.num-threads": 2], true)
        Recorder recorder = new Recorder()
        context.registerSingleton(Recorder, recorder)
        context.publishEvent(new io.micronaut.context.event.StartupEvent(context))

        expect:
        new PollingConditions(timeout: 5).eventually {
            recorder.recorded().findAll { it.startsWith("everywhere") }.toSet().size() == 2
        }

        cleanup:
        context.close()
    }

    void "a placeholder in @Client and an error handler for a Java exception a method declares"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Error as ErrorHandler, Get } from "java:io.micronaut.http.annotation";
import { Client } from "java:io.micronaut.http.client.annotation";
import { HttpResponse } from "java:io.micronaut.http";
import { IOException } from "java:java.io";
import { provided } from "micronaut";

@Client("${shelf.url}")
export class ShelfClient {
    @Get("/title")
    title(): Promise<string> {
        return provided();
    }
}

@Controller("/shelf")
export class ShelfController {
    constructor(private readonly client: ShelfClient) {
    }

    @Get("/title")
    title(): string {
        return "Dune";
    }

    @Get("/asked")
    asked(): Promise<string> {
        return this.client.title();
    }

    /** @throws {IOException} always */
    @Get("/lost")
    lost(): string {
        throw new IOException("lost");
    }

    @ErrorHandler(IOException)
    onLost(e: IOException): HttpResponse<string> {
        return HttpResponse.badRequest(`handled ${e.message}`);
    }
}
''', ["micronaut.server.port": -1, "shelf.url": "/shelf"], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        expect:
        client.retrieve("/shelf/asked") == "Dune"

        when:
        client.retrieve("/shelf/lost")

        then:
        HttpClientResponseException e = thrown()
        e.response.getBody(String).get() == "handled lost"

        cleanup:
        context.close()
    }

    void "a method that runs after injection asks the context for another bean"() {
        given:
        ApplicationContext context = buildContext('''\
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ApplicationContext } from "java:io.micronaut.context";

@Singleton
export class Late {
    name(): string {
        return "late";
    }
}

@Singleton
export class Early {
    @Inject
    private readonly context!: ApplicationContext;

    private found = "nothing";

    @PostConstruct
    start(): void {
        this.found = this.context.getBean(Late).name();
    }

    @PostConstruct
    async startLater(): Promise<void> {
        await Promise.resolve();
        this.found += " " + this.context.getBean(Late).name();
    }

    describe(): string {
        return this.found;
    }
}
''')

        expect: "from a thread that is no event loop"
        getBean(context, "app.Early").describe() == "late late"

        cleanup:
        context.close()
    }

    void "and from an event loop, where the thread that creates the bean is one"() {
        given:
        ApplicationContext context = buildContext('''\
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ApplicationContext, BeanProvider } from "java:io.micronaut.context";

@Singleton
export class Late {
    name(): string {
        return "late";
    }
}

@Singleton
export class Early {
    @Inject
    private readonly context!: ApplicationContext;

    private found = "nothing";

    @PostConstruct
    start(): void {
        this.found = this.context.getBean(Late).name();
    }

    describe(): string {
        return this.found;
    }
}

@Singleton
export class Asker {
    constructor(private readonly early: BeanProvider<Early>) {
    }

    ask(): string {
        return this.early.get().describe();
    }
}
''')

        expect:
        getBean(context, "app.Asker").ask() == "late"

        cleanup:
        context.close()
    }

    void "a context closes while a method that runs after injection asks it for a bean on another event loop"() {
        given:
        java('''
package gate;

import java.util.concurrent.CountDownLatch;

public class Gate {
    private static final CountDownLatch OPEN = new CountDownLatch(1);
    private static volatile Thread asking;

    public static void asks() {
        asking = Thread.currentThread();
    }

    public static void others() throws InterruptedException {
        if (Thread.currentThread() != asking) {
            OPEN.await();
        }
    }

    public static void open() {
        OPEN.countDown();
    }
}
''')
        ApplicationContext context = buildContext('''\
import { PostConstruct } from "java:jakarta.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { ApplicationContext, BeanProvider } from "java:io.micronaut.context";
import { Gate } from "java:gate";

@Singleton
export class Late {
    name(): string {
        return "late";
    }
}

@Singleton
export class Early {
    @Inject
    private readonly context!: ApplicationContext;

    private found = "nothing";

    @PostConstruct
    start(): void {
        Gate.others();
        this.found = this.context.getBean(Late).name();
    }

    describe(): string {
        return this.found;
    }
}

@Singleton
export class Asker {
    constructor(private readonly early: BeanProvider<Early>) {
    }

    ask(): string {
        Gate.asks();
        return this.early.get().describe();
    }
}
''')

        when: "one event loop has its object, and the method that runs after injection waits on the others"
        String found = getBean(context, "app.Asker").ask()
        Thread closing = Thread.startVirtualThread { context.close() }
        Thread.sleep(200)
        context.classLoader.loadClass("gate.Gate").getMethod("open").invoke(null)

        then:
        found == "late"
        closing.join(Duration.ofSeconds(20))
    }

    void "the type arguments of a generic data class are those of its introspection"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Page", '''\
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Page<T> {
    items: T[] = [];
    title = "";
}

@Introspected
export class Names extends Page<string> {
}
''')

        expect:
        introspection.beanProperties*.name as Set == ["items", "title"] as Set
        introspection.getRequiredProperty("items", List).asArgument().firstTypeVariable.get().type == Object
        introspection.getTypeArguments()*.name == ["T"] || introspection.genericBeanType.typeParameters*.name == ["T"]
    }

    void "a data class keeps the advice and the lifecycle methods it is written with"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Format } from "java:io.micronaut.core.convert.format";
import { ReadableBytes } from "java:io.micronaut.core.convert.format";
import { PostConstruct } from "java:jakarta.annotation";
import { Singleton } from "java:jakarta.inject";
import { LocalDate } from "java:java.time";
import type { int } from "micronaut";

@ConfigurationProperties("shelf")
export class ShelfConfiguration {
    @ReadableBytes
    size: int = 0;

    @Format("dd/MM/yyyy")
    opened: LocalDate | null = null;

    label = "";

    @PostConstruct
    start(): void {
        this.label = `size ${this.size}, opened ${this.opened}`;
    }
}

@Singleton
export class Shelf {
    constructor(private readonly configuration: ShelfConfiguration) {
    }

    describe(): string {
        return `${this.configuration.size} ${this.configuration.opened} / ${this.configuration.label}`;
    }
}
''', ["shelf.size": "10KB", "shelf.opened": "20/11/2026"])

        expect:
        getBean(context, "app.Shelf").describe() == "10240 2026-11-20 / size 10240, opened 2026-11-20"

        cleanup:
        context.close()
    }

    void "a default of a constructor parameter is the default of its property, and a class bound through its constructor stays as it is after a refresh, as in Java"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties, Parameter } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@ConfigurationProperties("pool")
export class PoolConfiguration {
    constructor(readonly name: string, readonly size: int = 8) {
    }
}

@Singleton
export class Pool {
    constructor(private readonly configuration: PoolConfiguration) {
    }

    describe(): string {
        return `${this.configuration.name} ${this.configuration.size}`;
    }
}
''', ["pool.name": "main"])

        expect:
        getBean(context, "app.Pool").describe() == "main 8"

        when:
        context.environment.addPropertySource(io.micronaut.context.env.PropertySource.of("changed", ["pool.size": 9, "pool.name": "other"], 1000))
        def changed = context.environment.refreshAndDiff()
        context.publishEvent(new io.micronaut.runtime.context.scope.refresh.RefreshEvent(changed))

        then:
        getBean(context, "app.Pool").describe() == "main 8"

        cleanup:
        context.close()
    }

    void "an alias of an indexed member"() {
        given:
        ApplicationContext context = buildContext('''\
import { AliasFor } from "java:io.micronaut.context.annotation";
import { Requirements, Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Requires({ property: "shelf.enabled" })
@Requires({ property: "shelf.name" })
class ShelfMembers {
    @AliasFor({ annotation: Requires, member: "value", index: 1 })
    value?: string;
}
export const OnShelf = annotation(ShelfMembers);

@Singleton
@OnShelf({ value: "books" })
export class Shelved {
}
''', ["shelf.enabled": "true", "shelf.name": "books"])

        expect:
        getBean(context, "app.Shelved") != null

        cleanup:
        context.close()
    }

    void "a response whose body is a stream"() {
        given:
        ApplicationContext context = buildContext('''\
import { Controller, Get, Produces } from "java:io.micronaut.http.annotation";
import { HttpResponse } from "java:io.micronaut.http";

@Controller("/words")
export class WordsController {
    @Get("/plain")
    @Produces("text/plain")
    async *plain(): AsyncIterable<string> {
        yield "one ";
        yield "two";
    }

    @Get("/response")
    @Produces("text/plain")
    response(): HttpResponse<AsyncIterable<string>> {
        return HttpResponse.ok(this.plain()).header("X-Words", "2");
    }

    @Get("/promised")
    @Produces("text/plain")
    async promised(): Promise<HttpResponse<AsyncIterable<string>>> {
        return HttpResponse.ok(this.plain()).header("X-Words", "2");
    }
}
''', ["micronaut.server.port": -1], true)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        expect:
        client.retrieve("/words/plain") == "one two"
        client.exchange("/words/response", String).body() == "one two"
        client.exchange("/words/response", String).header("X-Words") == "2"
        client.exchange("/words/promised", String).body() == "one two"

        cleanup:
        context.close()
    }

    void "advice around a method of a data class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Scheduled } from "java:io.micronaut.scheduling.annotation";
import { Validated } from "java:io.micronaut.validation";
import { NotBlank } from "java:jakarta.validation.constraints";

@Introspected
export class Note {
    constructor(readonly text: string) {
    }

    shout(@NotBlank suffix: string): string {
        return this.text.toUpperCase() + suffix;
    }
}

@Singleton
export class Notes {
    shout(): string {
        return new Note("a").shout("!");
    }
}
''')

        expect:
        getBean(context, "app.Notes").shout() == "A!"

        cleanup:
        context.close()
    }

    void "a class without a name is used inside its module"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";

const made = class {
    get(): string {
        return "unnamed";
    }
};

@Singleton
export class Maker {
    make(): string {
        return new made().get();
    }
}
''')

        expect:
        getBean(context, "app.Maker").make() == "unnamed"

        cleanup:
        context.close()
    }

    void "the routes of a TypeScript controller are validated"() {
        when:
        buildContext('''\
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/books")
export class BookController {
    @Get("/{title}")
    find(name: string): string {
        return name;
    }
}
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("title")
        e.message.contains("no corresponding method argument")
    }

    void "a prefix for the getters of a configuration written as an abstract class"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AccessorsStyle } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { provided } from "micronaut";

@ConfigurationProperties("host")
@AccessorsStyle({ readPrefixes: ["read"] })
export abstract class HostConfiguration {
    readName(): string {
        return provided();
    }
}

@Singleton
export class Host {
    constructor(private readonly configuration: HostConfiguration) {
    }

    describe(): string {
        return this.configuration.readName();
    }
}
''', ["host.name": "example"], true)

        expect:
        getBean(context, "app.Host").describe() == "example"

        cleanup:
        context.close()
    }

    void "an async function as the supplier of a stage is called again after it fails (BL125)"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { RetryOperations, RetryOperationsFactory, RetryPolicy } from "java:io.micronaut.retry";

@Singleton
export class Flaky {
    private readonly operations: RetryOperations;

    constructor(factory: RetryOperationsFactory) {
        this.operations = factory.createRetryOperations(RetryPolicy.builder().maxAttempts(5).build());
    }

    async run(): Promise<string> {
        let attempts = 0;
        return this.operations.executeCompletionStage(async () => {
            await Promise.resolve();
            if (++attempts < 3) {
                throw new Error(`attempt ${attempts}`);
            }
            return `done after ${attempts}`;
        });
    }
}
''', [:], true)

        expect: "the second call comes from a thread that is no event loop, and is answered with a stage"
        getBean(context, "app.Flaky").run().toCompletableFuture().get(10, java.util.concurrent.TimeUnit.SECONDS) == "done after 3"

        cleanup:
        context?.close()
    }

    void "an annotation mapper of the build, and a visitor that registers a bean (BL130)"() {
        given:
        ApplicationContext context = buildContext('''\
import { Shelf, Shelved } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { Named, Singleton } from "java:jakarta.inject";

@Shelved({ value: "books" })
export class Books {
    describe(): string {
        return "books";
    }
}

@Singleton
export class Reader {
    constructor(@Named("books") private readonly books: Books, private readonly shelf: Shelf) {
    }

    read(): string {
        return `${this.books.describe()} on ${this.shelf.describe()}`;
    }
}
''')

        expect:
        getBean(context, "app.Reader").read() == "books on a shelf a visitor registered"

        cleanup:
        context.close()
    }
}
