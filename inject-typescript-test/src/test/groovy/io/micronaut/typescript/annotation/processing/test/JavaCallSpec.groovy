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
import io.micronaut.context.RuntimeBeanDefinition
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.type.Argument
import io.micronaut.typescript.annotation.processing.test.fixture.Carried
import io.micronaut.typescript.annotation.processing.test.fixture.CarriedAroundInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.Desk
import io.micronaut.typescript.annotation.processing.test.fixture.ElsewhereInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.Envelope
import io.micronaut.typescript.annotation.processing.test.fixture.Finder
import io.micronaut.typescript.annotation.processing.test.fixture.Judge
import io.micronaut.typescript.annotation.processing.test.fixture.PagingInterceptor
import io.micronaut.typescript.annotation.processing.test.fixture.Slice
import io.micronaut.typescript.annotation.processing.test.fixture.Store
import io.micronaut.typescript.annotation.processing.test.fixture.Till
import io.micronaut.typescript.annotation.processing.test.fixture.Untyped
import io.micronaut.typescript.compiler.TypeScriptCompilationException
import reactor.core.publisher.Flux

import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * What passes between TypeScript and a Java object it calls: an object a Java method returns, and what a Java method
 * that declares no type is handed.
 */
class JavaCallSpec extends AbstractTypeScriptTypeElementSpec {

    void "a Java object that a Java method returns hands data over as the method of the bean does"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Store } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }

    label(): string {
        return `${this.title} (${this.pages})`;
    }

    toString(): string {
        return this.title;
    }
}

@Singleton
export class Library {
    constructor(private readonly store: Store<Book>) {
        store.save(new Book("Dune", 412));
        store.save(new Book("Emma", 474));
    }

    labels(): string[] {
        const slice = this.store.slice();
        return [slice.first().label(), slice.last().get().label(), slice.getContent().get(1).label()];
    }

    further(): string {
        const next = this.store.slice().next();
        return `${next.getNumber()} ${next.first() instanceof Book} ${next.first().label()}`;
    }

    async later(): Promise<string> {
        const slice = await this.store.laterSlice();
        return `${slice.first() instanceof Book} ${slice.getContent().get(0).label()}`;
    }

    given(): string {
        return this.store.slice().describe(new Book("Emma", 474));
    }
}
''', [:])
        Store store = new Store()
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, context.classLoader.loadClass("app.Book")), { store } as Supplier)
            .singleton(true).build())
        def library = getBean(context, "app.Library")

        expect: "what the returned object hands out is an object of the TypeScript class"
        library.labels() == ["Dune (412)", "Emma (474)", "Emma (474)"]

        and: "so is what an object returns that the returned object returned"
        library.further() == "1 true Dune (412)"

        and: "and what a stage gives that a method returned"
        library.later().toCompletableFuture().get(10, TimeUnit.SECONDS) == "true Dune (412)"

        and: "an object of TypeScript that it is given is the Java type of its class"
        library.given() == "app.Book true"

        cleanup:
        context?.close()
    }

    void "a Java object that is iterated hands data over in a loop, as its iterator does"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Found, Store } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }

    label(): string {
        return `${this.title} (${this.pages})`;
    }
}

@Singleton
export class Library {
    constructor(private readonly store: Store<Book>) {
    }

    fill(): void {
        this.store.save(new Book("Dune", 412));
        this.store.save(new Book("Emma", 474));
    }

    looped(): string {
        const labels: string[] = [];
        for (const hit of this.store.search()) {
            labels.push(`${hit.place()} ${hit.entity() instanceof Book} ${hit.entity().label()}`);
        }
        return labels.join(", ");
    }

    async waited(): Promise<string> {
        const labels: string[] = [];
        for (const hit of await this.store.searchAll()) {
            labels.push(hit.entity().label());
        }
        return labels.join(", ");
    }

    spread(): string {
        const [first, ...others] = this.store.search();
        const all = Array.from(this.store.search(), (hit) => hit.entity().title);
        return `${first.entity().label()}, ${others.length}, ${all}, ${this.store.search().iterator().next().entity().title}`;
    }

    ended(): string {
        for (const hit of this.store.search()) {
            return hit.entity().title;
        }
        return "none";
    }

    held(): string {
        const hits = this.store.search().hits();
        const best = this.store.best().get();
        const second = this.store.byPlace().get("p1")!;
        return [...hits, best, second].map(hit => `${hit.entity() instanceof Book} ${hit.entity().title}`).join(", ");
    }

    returned(): string {
        const hits = this.store.search().hits();
        return `${this.store.classes(hits)} ${this.store.classes([...hits])} ${this.store.classes(this.store.numbered(), this.store.all())}`;
    }

    found(): Found.Hit<Book>[] {
        return [...this.store.search()];
    }

    best(): Found.Hit<Book> {
        return this.store.best().get();
    }
}
''', [:])
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, context.classLoader.loadClass("app.Book")), { new Store() } as Supplier)
            .singleton(true).build())
        def library = getBean(context, "app.Library")
        library.fill()

        expect:
        library.looped() == "0 true Dune (412), 1 true Emma (474)"
        library.waited().toCompletableFuture().get(20, TimeUnit.SECONDS) == "Dune (412), Emma (474)"
        library.spread() == "Dune (412), 1, Dune,Emma, Dune"
        library.ended() == "Dune"

        and: "so does what a list, an optional or a map holds"
        library.held() == "true Dune, true Emma, true Dune, true Emma"

        and: "Java is given back the objects it handed out"
        library.returned() == "Book0Book1 Book0Book1 BookBookBookBook"
        library.found()*.entity()*.title == ["Dune", "Emma"]
        library.best().entity().title == "Dune"

        cleanup:
        context?.close()
    }

    void "a collection of data that a Java method returned goes back to Java as the Java beans"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Store } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }
}

@Singleton
export class Library {
    constructor(private readonly store: Store<Book>) {
    }

    all() {
        return this.store.all();
    }

    found() {
        return this.store.find(1);
    }

    numbered() {
        return this.store.numbered();
    }

    untyped(): unknown {
        return this.store.all();
    }

    read(): string {
        return this.store.all().get(1).title + " " + this.store.numbered().get("0")!.title;
    }
}
''', [:])
        Store store = new Store()
        Class book = context.classLoader.loadClass("app.Book")
        store.save(book.newInstance("Dune", 412))
        store.save(book.newInstance("Emma", 474))
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, book), { store } as Supplier)
            .singleton(true).build())
        def library = getBean(context, "app.Library")

        expect: "TypeScript reads the list and the map with objects of its class"
        library.read() == "Emma Dune"

        and: "a list that TypeScript hands back holds the Java beans, and not objects of JavaScript"
        library.all().every { book.isInstance(it) }
        library.all()*.title == ["Dune", "Emma"]

        and: "so do an optional and a map"
        book.isInstance(library.found().get())
        library.numbered().collectEntries { [it.key, it.value.title] } == ["0": "Dune", "1": "Emma"]
        library.numbered().values().every { book.isInstance(it) }

        and: "a list that is handed back where no type is declared holds no object of JavaScript"
        library.untyped().size() == 2
        library.untyped().every { !(it instanceof org.graalvm.polyglot.Value) }

        cleanup:
        context?.close()
    }

    void "data that a Java object from outside hands over is read as the object of its class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Envelope } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }

    label(): string {
        return `${this.title} (${this.pages})`;
    }
}

@Singleton
export class Reader {
    read(envelope: Envelope<Book>): string {
        const book = envelope.body();
        return `${book.title} ${book.pages} ${book.label()}`;
    }

    found(envelope: Envelope<Book>): string {
        const label = envelope.getBody().map((book) => book.label());
        return label.isPresent() ? label.get() : "none";
    }

    write(envelope: Envelope<Book>): string {
        const book = envelope.body();
        try {
            book.pages = 500;
            return "written";
        } catch (e) {
            return e instanceof TypeError ? "refused" : String(e);
        }
    }

    missing(envelope: Envelope<Book>): string {
        return String((envelope.body() as any).isbn) + " " + String((envelope as any).isbn);
    }
}
''', [:])
        def book = new CompiledIntrospector(context.classLoader).getIntrospection(context.classLoader.loadClass("app.Book")).instantiate("Dune", 412)
        def reader = getBean(context, "app.Reader")

        expect: "the fields and the methods of the class are found on the copy Java holds"
        reader.read(new Envelope(book)) == "Dune 412 Dune (412)"
        reader.found(new Envelope(book)) == "Dune (412)"

        and: "it is read only: an assignment fails, where it would otherwise be lost"
        reader.write(new Envelope(book)) == "refused"
        book.pages == 412

        and: "a member neither has is undefined, as it is of any other Java object"
        reader.missing(new Envelope(book)) == "undefined undefined"

        cleanup:
        context?.close()
    }

    void "bytes are Java's array to TypeScript, and an array of TypeScript is copied where Java takes bytes"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { ByteCodec } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { bytes, int } from "micronaut";

@Singleton
export class Wire {
    size(data: bytes): int {
        return data.length;
    }

    last(data: bytes): int {
        return data[data.length - 1];
    }

    made(): bytes {
        return new Uint8Array([104, 105, 200]);
    }

    same(data: bytes): bytes {
        return data;
    }

    hex(): string {
        const codec = new ByteCodec();
        return codec.hex(new Uint8Array([1, 200, 255])) + " " + codec.hex([1, 2]) + " " + codec.hex(codec.of("hi"));
    }

    text(): string {
        return String.fromCharCode(...Uint8Array.from(new ByteCodec().of("hi")));
    }
}
''', [:])
        def wire = getBean(context, "app.Wire")
        byte[] data = [1, 2, -56]

        expect: "a method is given the bytes of Java, which are read by index"
        wire.size(data) == 3
        wire.last(data) == -56

        and: "what it returns is a Java array: a copy of an array of TypeScript, or the array it was given"
        wire.made() == [104, 105, -56] as byte[]
        wire.same(data).is(data)

        and: "a Java method that takes bytes is given a Uint8Array, an array of numbers or bytes of Java"
        wire.hex() == "01c8ff 0102 6869"

        and: "the bytes Java returns are copied to a Uint8Array where TypeScript wants one"
        wire.text() == "hi"

        cleanup:
        context?.close()
    }

    void "a Uint8Array is bytes where the Java type is a type variable or Object"() {
        given:
        java('''
package handed;

import java.util.Arrays;
import java.util.Collection;

public class Entries<K, V> {
    public static String nameOf(Object value) {
        return value instanceof byte[] bytes ? "bytes " + Arrays.toString(bytes) : value.getClass().getSimpleName() + " " + value;
    }

    public String set(K key, V value) {
        return nameOf(key) + "=" + nameOf(value);
    }

    public String all(Collection<V> values) {
        StringBuilder names = new StringBuilder();
        for (Object value : values) {
            names.append(nameOf(value)).append(';');
        }
        return names.toString();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { Entries } from "java:handed";
import type { bytes, int } from "micronaut";
import { Buffer } from "node:buffer";

@Singleton
export class Keys {
    typed(): string {
        return new Entries<bytes, bytes>().set(new Uint8Array([107, 200]), Buffer.from("v"));
    }

    // more than the few that are read one by one, from the middle of a buffer
    many(): string {
        const all = Uint8Array.from({ length: 40 }, (_, index) => index);
        return Entries.nameOf(all.subarray(10, 30));
    }

    held(): string {
        return new Entries<string, bytes>().all([new Uint8Array([1]), new Uint8Array(0)]);
    }

    numbers(): string {
        return new Entries<int[], number[]>().set([1, 2], [1.5]);
    }

    wide(): string {
        return Entries.nameOf(new Uint16Array([1, 300]));
    }
}
''', [:])
        def keys = getBean(context, "app.Keys")

        expect: "a Uint8Array and a Buffer are a Java array, whatever their length and where they start"
        keys.typed() == "bytes [107, -56]=bytes [118]"
        keys.many() == "bytes " + (10..29).toList()

        and: "also as elements of a collection"
        keys.held() == "bytes [1];bytes [];"

        and: "an array of numbers, and one of wider numbers, says nothing of bytes: it is a list"
        keys.numbers() == "ArrayList [1, 2]=ArrayList [1.5]"
        keys.wide() == "ArrayList [1, 300]"

        cleanup:
        context?.close()
    }

    void "what an async generator returns is a publisher where a Java method takes one"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Collector } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

async function* ticks(): AsyncGenerator<string> {
    for (let i = 1; i <= 3; i++) {
        yield "tick " + i;
    }
}

@Singleton
export class Ticker {
    async collected(): Promise<string> {
        const items = await new Collector().collect(ticks());
        return items.toString();
    }
}
''', [:])
        def ticker = getBean(context, "app.Ticker")

        expect: "Java subscribes, and is given the items as they are asked for"
        ticker.collected().toCompletableFuture().get(10, TimeUnit.SECONDS) == "[tick 1, tick 2, tick 3]"

        cleanup:
        context?.close()
    }

    void "a call that is carried to an event loop runs with the propagated context of the caller"() {
        given:
        ApplicationContext context = buildContext('''\
import { PropagatedContext } from "java:io.micronaut.core.propagation";
import { Singleton } from "java:jakarta.inject";
import { Carried } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Reader {
    label(): string {
        const carried = PropagatedContext.getOrEmpty().find(Carried);
        return carried.isPresent() ? carried.get().label() : "none";
    }
}
''', [:])
        def reader = getBean(context, "app.Reader")

        expect: "what the calling thread propagates is there for the call, and gone after it"
        reader.label() == "none"
        PropagatedContext.getOrEmpty().plus(new Carried("acme")).propagate({ reader.label() } as Supplier) == "acme"
        reader.label() == "none"

        cleanup:
        context?.close()
    }

    void "a Java object that a method of the class returns hands data over, where the framework implements it or advice runs around it"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { type AsyncPages, CarriedAround, Paging, type ReactivePages, type Slice } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { JavaList, JavaPublisher, int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }

    label(): string {
        return `${this.title} (${this.pages})`;
    }
}

export interface Books extends AsyncPages<Book>, ReactivePages<Book> {
}

@Paging
export abstract class Books {
    abstract save(book: Book): void;
    abstract page(): Slice<Book>;
    abstract laterPage(): Promise<Slice<Book>>;
    abstract pages(): Slice<Book>[];
    abstract javaPages(): JavaList<Slice<Book>>;
    abstract laterPages(): Promise<Slice<Book>[]>;
    abstract nothing(): Promise<Slice<Book> | null>;
    abstract fluxPages(): JavaPublisher<Slice<Book>>;
}

@Singleton
export class Shop {
    constructor(private readonly books: Books) {
    }

    @CarriedAround("advice")
    async advised(): Promise<Slice<Book>> {
        return this.books.laterPage();
    }

    handedOn(): JavaPublisher<Slice<Book>> {
        return this.books.fluxPages();
    }
}

@Singleton
export class Library {
    constructor(private readonly books: Books, private readonly shop: Shop) {
    }

    async labels(): Promise<string> {
        this.books.save(new Book("Dune", 412));
        const slices = [this.books.page(), await this.books.laterPage(), this.books.pages()[0], this.books.javaPages().get(0),
            (await this.books.laterPages())[0], await this.shop.advised()];
        return slices.map((slice) => `${slice.getNumber()} ${slice.first() instanceof Book} ${slice.getContent().get(0).label()}`).join(", ")
            + `, ${await this.books.nothing()}`;
    }

    async inherited(): Promise<string> {
        const slice = await this.books.findAll(9);
        const all = await this.books.findAll();
        return `${slice.getNumber()} ${slice.first() instanceof Book} ${slice.getContent().get(0).label()}, ${all.size()} ${all.get(0).label()}`;
    }

    async published(): Promise<string> {
        const slices = [(await this.books.monoPage())!, (await this.books.monoPages())!.get(0)];
        for await (const slice of this.books.fluxPages()) {
            slices.push(slice);
        }
        for await (const slice of this.books.monoPage()) {
            slices.push(slice);
        }
        for await (const slice of this.shop.handedOn()) {
            slices.push(slice);
        }
        const book = await this.books.monoBook();
        return slices.map((slice) => `${slice.getNumber()} ${slice.first() instanceof Book} ${slice.getContent().get(0).label()}`).join(", ")
            + `, ${book instanceof Book}`;
    }
}
''')
        context.registerSingleton(new PagingInterceptor())
        context.registerSingleton(new CarriedAroundInterceptor())
        def library = getBean(context, "app.Library")

        expect: "each is a view of the object, whose items are objects of the TypeScript class"
        library.labels().toCompletableFuture().get(10, TimeUnit.SECONDS) == "1 true Dune (412), 2 true Dune (412), 3 true Dune (412), 3 true Dune (412), 4 true Dune (412), 2 true Dune (412), null"

        and: "so is what the method of an interface of Java gives later, beside one of the same name that gives a list"
        library.inherited().toCompletableFuture().get(10, TimeUnit.SECONDS) == "9 true Dune (412), 1 Dune (412)"

        and: "so is what a publisher gives, awaited or iterated, and a publisher of data gives the data as before"
        library.published().toCompletableFuture().get(10, TimeUnit.SECONDS) == "5 true Dune (412), 8 true Dune (412), 6 true Dune (412), 7 true Dune (412), 5 true Dune (412), 6 true Dune (412), 7 true Dune (412), true"

        and: "Java that the class hands the publisher on to gets the object the publisher gives"
        Flux.from(getBean(context, "app.Shop").handedOn()).blockFirst() instanceof Slice

        cleanup:
        context?.close()
    }

    void "a method the framework implements is given copies that any thread may read"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Elsewhere } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import { provided } from "micronaut";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, public pages: int) {
    }

    toString(): string {
        return this.title;
    }
}

@Elsewhere
export class Archive {
    keep(books: Book[], byTitle: Map<string, Book>, first: Book, count: int, note: string | null): Promise<string> {
        return provided();
    }
}

@Singleton
export class Clerk {
    constructor(private readonly archive: Archive) {
    }

    file(): Promise<string> {
        const dune = new Book("Dune", 412);
        return this.archive.keep([dune, new Book("Emma", 474)], new Map([["Dune", dune]]), dune, 2, null);
    }
}
''')
        context.registerSingleton(new ElsewhereInterceptor())
        def clerk = getBean(context, "app.Clerk")

        when: "the implementation reads what it was given on a thread of its own"
        String kept = clerk.file().toCompletableFuture().get(10, TimeUnit.SECONDS)

        then: "a list, a map and an object of a data class are Java's own, with what they hold copied"
        kept == "java.util.ArrayList [Dune, Emma]; io.micronaut.context.typescript.JsKeyedMap {Dune=Dune}; app.Book Dune; java.lang.Integer 2; nothing; "

        cleanup:
        context?.close()
    }

    void "a Java method that declares no type is handed a copy of a plain object and of an array"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import type { Untyped } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Desk {
    constructor(private readonly untyped: Untyped) {
    }

    types(): string[] {
        return [
            this.untyped.describe({ title: "no class", tags: ["a"], inner: { pages: 1 } }),
            this.untyped.describe(["a", { title: "in a list" }]),
            this.untyped.describe(new Map([["a", 1]])),
            this.untyped.typeOf(() => 1),
            this.untyped.describe("text")
        ];
    }
}
''', [:])
        context.registerSingleton(Untyped, new Untyped())

        when:
        List<String> types = getBean(context, "app.Desk").types()

        then: "an object, an array and a Map arrive as Java's own map and list, with what they hold copied"
        types[0] == "java.util.LinkedHashMap {title=no class, tags=[a], inner={pages=1}}"
        types[1] == "java.util.ArrayList [a, {title=in a list}]"
        types[2].endsWith("{a=1}")
        !types[2].contains("Polyglot")

        and: "a function is still what the engine hands over, and a value is a value"
        types[3].contains("Polyglot")
        types[4] == "java.lang.String text"

        cleanup:
        context?.close()
    }

    void "a name of an injected Java object that has a method that blocks and others that do not"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Desk } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Search {
    constructor(private readonly desk: Desk) {
    }

    async key(): Promise<string> {
        return await this.desk.find("k");
    }

    functions(): string {
        const one: string = this.desk.find(key => key);
        const two: string = this.desk.find((key: string, other: string) => key + other);
        return `${one}, ${two}`;
    }
}
''', [:])
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Desk), { new Desk() } as Supplier)
            .singleton(true).build())
        def search = getBean(context, "app.Search")

        expect: "the one that blocks runs off the loop, and a function goes to the one that takes as many parameters"
        search.key().toCompletableFuture().get(5, TimeUnit.SECONDS) == "k elsewhere"
        search.functions() == "one a, two ab"

        cleanup:
        context?.close()
    }

    void "a bean that a method of an injected Java object returns is the object of the event loop"() {
        given:
        ApplicationContext context = buildContext('''\
import { ApplicationContext, BeanProvider } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export abstract class Engine {
    abstract cylinders(): int;
}

@Singleton
export class V8Engine extends Engine {
    readonly name: string = "V8";

    cylinders(): int {
        return 8;
    }
}

@Singleton
export class Garage {
    constructor(private readonly context: ApplicationContext, private readonly provider: BeanProvider<Engine>, private readonly own: V8Engine) {
    }

    describe(): string {
        const found = this.context.getBean(V8Engine);
        const byType = this.context.getBean(Engine);
        const maybe = this.context.findBean(V8Engine);
        let count = 0;
        let same = true;
        for (const engine of this.context.getBeansOfType(Engine)) {
            count++;
            same = same && engine === this.own;
        }
        return [found === this.own, found instanceof V8Engine, found.name, byType === this.own, maybe.get() === this.own, count, same,
            this.provider.get() === this.own, this.context.containsBean(V8Engine)].join(" ");
    }
}
''')

        expect: "the bean the context hands out is the object the class was given, with its fields and its class"
        getBean(context, "app.Garage").describe() == "true true V8 true true 1 true true true"

        cleanup:
        context.close()
    }

    void "a type of the JDK that the Java API names and no source imports is declared, the Stream of a provider"() {
        given:
        ApplicationContext context = buildContext('''\
import { BeanProvider } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";

export abstract class Engine {
    abstract name(): string;
}

@Singleton
export class V8Engine extends Engine {
    name(): string {
        return "V8";
    }
}

@Singleton
export class Garage {
    constructor(private readonly provider: BeanProvider<Engine>) {
    }

    names(): string {
        return [...this.provider.stream().map(engine => engine.name()).toList()].join(",") + " " + this.provider.stream().count();
    }
}
''')

        expect: "the stream is a Java stream that TypeScript calls as declared"
        getBean(context, "app.Garage").names() == "V8 1"

        cleanup:
        context.close()
    }

    void "a type of the JDK has the default methods of the interfaces it implements"() {
        given: "an interface of a package that no source imports"
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { ZonedDateTime } from "java:java.time";

@Singleton
export class Clocks {
    // of ChronoZonedDateTime
    millis(): number {
        return ZonedDateTime.parse("1970-01-01T00:00:01Z").toInstant().toEpochMilli();
    }
}
''')

        expect:
        getBean(context, "app.Clocks").millis() == 1000d

        cleanup:
        context?.close()
    }

    void "a call that the Stream of a provider does not have is a type error, where it was any before"() {
        when:
        buildBeanDefinition("app", "Garage", '''
import { BeanProvider } from "java:io.micronaut.context";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Garage {
    constructor(private readonly provider: BeanProvider<string>) {
    }

    count(): number {
        return this.provider.stream().size();
    }
}
''')

        then:
        def e = thrown(TypeScriptCompilationException)
        e.message.contains("TS2339: Property 'size' does not exist on type 'Stream<string>'.")
    }

    void "a collection of the JDK that a source imports by its name is the type the Java API returns"() {
        given:
        ApplicationContext context = buildContext('''\
import { List, Map, Set } from "java:java.util";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Tags {
    describe(): string {
        const tags: Set<string> = Set.of("a", "b");
        const names: List<string> = List.of("x", "y");
        const sizes: Map<string, number> = Map.of("x", 1);
        const entry: Map.Entry<string, number> = Map.entry("k", 2);
        const unknown: unknown = names;
        const listed = unknown instanceof List ? unknown.get(0) : "none";
        return [tags.size(), tags.contains("a"), names.get(1), sizes.get("x"), listed, unknown instanceof Set, entry.getKey() + entry.getValue()].join(" ");
    }
}
''')

        expect: "what Set.of() returns is a Set, and so for a list and a map, instanceof narrows to the type, and Map.Entry is the type Map nests"
        getBean(context, "app.Tags").describe() == "2 true y 1 x false k2"

        cleanup:
        context.close()
    }

    void "what an async function fails with after its first await is reported where Java takes nothing from it"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Callbacks } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Handlers {
    onTheLoop(): void {
        // Runnable.run returns nothing, and is called on this loop
        Callbacks.now(async () => {
            await null;
            throw new Error("late first");
        });
    }

    elsewhere(): void {
        // Runnable.run returns nothing, and is called by another thread
        Callbacks.elsewhere(async () => {
            await null;
            throw new Error("late elsewhere");
        });
    }
}
''')
        List<Throwable> reported = new java.util.concurrent.CopyOnWriteArrayList<>()
        eventLoops(context).loops().each { loop -> loop.onUncaughtError { reported << it } }
        def handlers = getBean(context, "app.Handlers")

        when:
        handlers.onTheLoop()
        handlers.elsewhere()

        then: "each failure reaches the handler of uncaught errors of the loop"
        new spock.util.concurrent.PollingConditions(timeout: 5).eventually {
            assert reported*.message.findAll { it?.contains("late") }.sort() == ["Error: late elsewhere", "Error: late first"]
        }

        cleanup:
        context?.close()
    }

    void "an array, a Set and a Map of JavaScript are what a Java method takes as a collection"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Collected } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Collections {
    all(): string[] {
        return [
            Collected.list(["a", "b"]),
            Collected.collection(["c", "d"]),
            Collected.iterable(["e", "f"]),
            Collected.set(new Set(["h", "g"])),
            Collected.map(new Map([["y", 2], ["x", 1]])),
            Collected.map({ z: 3, w: 4 })
        ];
    }
}
''')

        expect: "they type-check where the declarations name the collection, and Java is given them as copies"
        getBean(context, "app.Collections").all() == ["a,b ArrayList", "c,d", "e,f", "g,h", "{x=1, y=2}", "{w=4, z=3}"]

        cleanup:
        context?.close()
    }

    void "a collection of collections takes those of JavaScript at each level"() {
        given:
        java('''
package nested;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class Providers {
    public static String nameOf(Object value) {
        if (value instanceof byte[] bytes) {
            return "bytes " + bytes.length;
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder names = new StringBuilder("map");
            map.forEach((key, held) -> names.append(' ').append(key).append('=').append(nameOf(held)));
            return names.toString();
        }
        if (value instanceof Collection<?> values) {
            StringBuilder names = new StringBuilder(value instanceof Set<?> ? "set" : "list");
            values.forEach(held -> names.append(' ').append(nameOf(held)));
            return names.toString();
        }
        return String.valueOf(value);
    }

    public String keys(Map<String, Map<String, Object>> providers) {
        return nameOf(providers);
    }

    public String rows(List<Map<String, Object>> rows) {
        return nameOf(rows);
    }

    public String headers(Map<String, List<String>> headers) {
        return nameOf(headers);
    }

    public String deep(Collection<? extends List<Set<String>>> values) {
        return nameOf(values);
    }

    public <T> T first(List<List<T>> values) {
        return values.get(0).get(0);
    }

    public String visit(Visitor visitor) {
        return visitor.visit(Map.of("a", List.of("b", "c")));
    }

    public interface Visitor {
        String visit(Map<String, List<String>> headers);
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { List, Map as JavaMap } from "java:java.util";
import { Providers } from "java:nested";

@Singleton
export class Calls {
    private readonly providers = new Providers();

    keys(): string {
        return this.providers.keys({ local: { key: new Uint8Array(96) } });
    }

    mixed(): string {
        return this.providers.keys(new Map([["local", JavaMap.of("key", "java")]]));
    }

    rows(): string {
        return this.providers.rows([{ name: "a" }, new Map([["name", "b"]])]);
    }

    headers(): string {
        return this.providers.headers({ Accept: ["text/html"], Allow: List.of("GET") });
    }

    deep(): string {
        return this.providers.deep([[new Set(["x"])]]);
    }

    first(): string {
        const first: string = this.providers.first([["inferred"]]);
        return first.toUpperCase();
    }

    // what Java hands a function is Java's own, at each level
    visit(): string {
        return this.providers.visit(headers => `${headers.size()} ${headers.get("a")!.get(1)}`);
    }
}
''', [:])
        def calls = getBean(context, "app.Calls")

        expect: "Java is given its own collections, as deep as they go"
        calls.keys() == "map local=map key=bytes 96"
        calls.mixed() == "map local=map key=java"
        calls.rows() == "list map name=a map name=b"
        calls.headers() == "map Accept=list text/html Allow=list GET"
        calls.deep() == "list list set x"

        and: "the type of an element is inferred from the inner array"
        calls.first() == "INFERRED"

        and: "a function is handed the collections of Java"
        calls.visit() == "1 c"

        cleanup:
        context?.close()
    }

    void "an await of a publisher of one result, of a Java object no class is injected with, gives the result"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Lookups } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Finder {
    async found(): Promise<string> {
        const lookups = Lookups.create("found ");
        const one = await lookups.find("one");
        const both = `${one}, ${await lookups.find("two")}`;
        return `${both}, ${(await lookups.find((await lookups.find("nested")) ?? ""))}`;
    }

    async failed(): Promise<string> {
        try {
            await Lookups.create("").fail("thing");
            return "not failed";
        } catch (e) {
            return "failed";
        }
    }

    async several(): Promise<string> {
        const items: string[] = [];
        for await (const item of Lookups.create("").all()) {
            items.push(item);
        }
        return items.join(",");
    }
}
''')
        def finder = getBean(context, "app.Finder")

        expect: "each await is of the result, nested ones too, and a publisher of several is iterated as before"
        finder.found().toCompletableFuture().get(5, TimeUnit.SECONDS) == "found one, found two, found found nested"
        finder.failed().toCompletableFuture().get(5, TimeUnit.SECONDS) == "failed"
        finder.several().toCompletableFuture().get(5, TimeUnit.SECONDS) == "a,b"

        cleanup:
        context?.close()
    }

    void "an object or a Map of JavaScript goes to the method of a name that takes a map, where another takes an Object"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Expander } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Expansions {
    all(): string[] {
        return [Expander.expand({ name: "Fred" }), Expander.expand(new Map<string, unknown>([["age", 45]])), Expander.expand("a string")];
    }
}
''')

        expect:
        getBean(context, "app.Expansions").all() == ["map {name=Fred}", "map {age=45}", "object String"]

        cleanup:
        context?.close()
    }

    void "a function goes to the overload whose interface takes as many parameters as it declares, where both return nothing"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Callbacks } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Either {
    both(): string[] {
        let ran = 0;
        const none = Callbacks.voids(() => { ran++; });
        const one = Callbacks.voids((given: string) => { ran++; });
        return [none, one, `ran ${ran}`];
    }
}
''')

        expect:
        getBean(context, "app.Either").both() == ["runnable", "consumer", "ran 2"]

        cleanup:
        context?.close()
    }

    void "a method that implements a Java method returning a collection returns an array, a Set or a Map of TypeScript"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Listing } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Mine implements Listing.Required {
    names(): string[] {
        return ["a", "b"];
    }

    tags(): Set<string> {
        return new Set(["x"]);
    }

    counts(): Map<string, number> {
        return new Map([["a", 1]]);
    }
}
''')
        def mine = getBean(context, "app.Mine")

        expect: "Java is given the collections of Java"
        mine.names() == ["a", "b"]
        mine.names() instanceof List
        mine.tags() == ["x"] as Set
        mine.counts() == [a: 1]

        cleanup:
        context?.close()
    }

    void "a method that implements a Java method returning an interface returns what implements its Required type"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Shape, Shapes } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

class Polygon implements Shape.Required {
    constructor(private readonly count: number) {
    }

    sides(): number {
        return this.count;
    }
}

@Singleton
export class Workshop implements Shapes.Required {
    create(sides: number): Polygon {
        return new Polygon(sides);
    }
}
''')
        def workshop = getBean(context, "app.Workshop")

        when:
        def shape = workshop.create(5)

        then: "Java is given a Shape, whose default method calls the method TypeScript wrote"
        shape instanceof io.micronaut.typescript.annotation.processing.test.fixture.Shape
        shape.sides() == 5
        shape.describe() == "5 sides"

        cleanup:
        context?.close()
    }

    void "a Java method that takes an interface takes what implements its Required type"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Shape, ShapeReader } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

class Square implements Shape.Required {
    sides(): number {
        return 4;
    }
}

@Singleton
export class Reader {
    read(): string {
        return ShapeReader.read(new Square());
    }
}
''')
        def reader = getBean(context, "app.Reader")

        expect: "Java calls the default method on the object TypeScript made"
        reader.read() == "4 sides"

        cleanup:
        context?.close()
    }

    void "a method that returns a promise or an async generator of a type variable of its class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";

export class Box<T> {
    constructor(private readonly content: T) {
    }

    async value(): Promise<T> {
        return this.content;
    }

    async *values(): AsyncGenerator<T> {
        yield this.content;
        yield this.content;
    }
}

@Singleton
export class Names extends Box<string> {
    constructor() {
        super("Ada");
    }
}
''')
        def names = getBean(context, "app.Names")

        expect: "Java is given the promise and the publisher of what the subclass binds the variable to"
        names.value().get(10, java.util.concurrent.TimeUnit.SECONDS) == "Ada"
        reactor.core.publisher.Flux.from(names.values()).collectList().block(java.time.Duration.ofSeconds(10)) == ["Ada", "Ada"]

        cleanup:
        context?.close()
    }

    void "a class goes to the overload that takes one, and not to the one that takes a map"() {
        given:
        ApplicationContext context = buildContext('''
import { StringBuilder } from "java:java.lang";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Options } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Introspected
export class Parcel {
    constructor(readonly label: string) {
    }
}

@Singleton
export class Finder {
    find(): string[] {
        return [
            Options.find("java", StringBuilder).get().getName(),
            Options.find("typescript", Parcel).get().getName(),
            Options.find("object", { size: 3 }),
            Options.find("map", new Map([["size", 4]]))
        ];
    }
}
''', [:])

        expect:
        getBean(context, "app.Finder").find() == ["java.lang.StringBuilder", "app.Parcel", "object map {size=3}", "map map {size=4}"]

        cleanup:
        context?.close()
    }

    void "a class goes to the overload that takes one, and a function to the one that takes a function"() {
        given:
        ApplicationContext context = buildContext('''
import { StringBuilder } from "java:java.lang";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { Options } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Introspected
export class Parcel {
    constructor(readonly label: string = "none") {
    }
}

@Singleton
export class Prices {
    priceOf(): number {
        return 1;
    }
}

@Singleton
export class Caller {
    classes(): string[] {
        return [
            Options.bean(Prices, "priceOf"),
            Options.bean(Parcel, "label"),
            Options.bean(StringBuilder, "length"),
            Options.bean(Named, "value"),
            Options.type(Prices),
            Options.type(StringBuilder)
        ];
    }

    others(): string[] {
        return [
            Options.bean(() => "made", "length"),
            Options.bean(function () { return "written"; }, "length"),
            Options.bean(new Parcel("a"), "label"),
            Options.type((value: any) => value + "!"),
            Options.type(String)
        ];
    }
}
''', [:])
        def caller = getBean(context, "app.Caller")

        expect:
        caller.others() == ["supplier made length", "supplier written length", "object label", "function a!", "function a"]
        caller.classes() == ["class app.Prices priceOf", "class app.Parcel label", "class java.lang.StringBuilder length",
                             "class jakarta.inject.Named value", "class app.Prices", "class java.lang.StringBuilder"]

        cleanup:
        context?.close()
    }

    void "of two overloads, a map and a function go each to its own"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Options } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Reader {
    read(): string[] {
        return [
            Options.read({ size: 3 }),
            Options.read(new Map([["size", 4]])),
            Options.read((name) => name + "!"),
            Options.accept({ a: 1, b: 2 }),
            Options.accept((value) => value.length === 3)
        ];
    }
}
''')
        def reader = getBean(context, "app.Reader")

        expect: "an object and a Map are copied to the map, and a function is the functional interface"
        reader.read() as List == ["map {size=3}", "map {size=4}", "function size!", "map 2", "check true"]

        cleanup:
        context?.close()
    }

    void "of two overloads, the one that takes a subtype of what the other takes is called with one, in any order"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Finder } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Finding {
    constructor(private readonly finder: Finder) {}

    async find(): Promise<string> {
        // each result is of the type that the overload returns
        const page: number = await this.finder.find(new Finder.Paged(3));
        const sorted: string = await this.finder.find(new Finder.Order());
        return page + " " + sorted;
    }

    async kinds(): Promise<string> {
        const kinds: string[] = [];
        for (const value of [new Finder.Order(), true, "text", 5]) {
            kinds.push(await this.finder.kind(value));
        }
        return kinds.join(" ");
    }
}
''')
        context.registerSingleton(new Finder())
        def finding = getBean(context, "app.Finding")

        expect:
        finding.find().toCompletableFuture().get(10, TimeUnit.SECONDS) == "3 sorted"
        finding.kinds().toCompletableFuture().get(10, TimeUnit.SECONDS) == "object object text number"

        cleanup:
        context?.close()
    }

    void "a method that implements a Java method returning a functional interface returns a function"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Parsing } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Lengths implements Parsing.Required {
    parser(): (text: string) => number {
        return (text) => text.length;
    }

    check(minimum: number): (value: string) => boolean {
        return (value) => value.length >= minimum;
    }
}
''')
        def lengths = getBean(context, "app.Lengths")

        expect: "Java is given the functional interfaces, which call the functions"
        lengths.parser().apply("three") == 5
        lengths.check(3).accepts("abc")
        !lengths.check(4).accepts("abc")

        cleanup:
        context?.close()
    }

    void "a function that Java hands back is an object of the interface it was given as"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Rule } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Singleton
export class Asker {
    private readonly long = Rule.where<string>((value, least) => value.length > least);
    private readonly first = Rule.where<string>((value, least) => value.startsWith("a"));
    private readonly book = new Rule.Book();

    own(): string {
        return `${this.long.matches("abc", 3)} ${this.first.matches("abc", 3)}`;
    }

    joined(): string {
        return `${this.long.or(this.first).matches("abc", 3)} ${this.long.or((value, least) => false).matches("abc", 3)}`;
    }

    told(): string {
        return this.book.tell(this.long.or(this.first)) + ", " + this.book.tell(this.long);
    }

    generic(): string {
        return [this.book.call(values => values.get(1)), this.book.largest(values => values.get(1)), this.book.unmade(values => values.get(0)),
            this.book.size(() => 3)].join();
    }

    async asked(): Promise<string> {
        return await this.book.ask(this.first) + ", " + await this.book.ask(this.long.or(this.first));
    }
}
''')
        def asker = getBean(context, "app.Asker")

        expect:
        asker.own() == "false true"
        asker.joined() == "true false"
        asker.told() == "rule true, rule false"
        asker.generic() == "b,c,a,3"
        asker.asked().toCompletableFuture().get(10, TimeUnit.SECONDS) == "rule true, rule true"

        cleanup:
        context.close()
    }

    void "a function given to a method that blocks runs on the loop, and the method waits for all it does"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Till } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Introspected
export class Named implements Till.Sorted {
    constructor(public name: string) {
    }

    property(): string {
        return this.name;
    }
}

@Singleton
export class Clerk {
    constructor(private readonly till: Till) {
    }

    async plain(): Promise<string> {
        return await this.till.within(till => till.state());
    }

    async waiting(): Promise<string> {
        return await this.till.within(async till => {
            const first = await this.till.later();
            await new Promise(resolve => setTimeout(resolve, 5));
            till.add("work");
            return `${first} ${till.state()} ${await this.till.later()}`;
        });
    }

    async failing(): Promise<string> {
        try {
            await this.till.within(async till => {
                await this.till.later();
                till.add("work");
                throw new Error("no change");
            });
            return "ended";
        } catch (e) {
            return (e as Error).message;
        }
    }

    async listed(): Promise<number> {
        const names = await this.till.within(() => ["a", "b"]);
        return names.length;
    }

    async ordered(): Promise<string> {
        return await this.till.order(this.till.sorted());
    }

    async started(): Promise<string> {
        return await this.till.started(async () => {
            await new Promise(resolve => setTimeout(resolve, 20));
            this.till.add("settled");
            return "done";
        });
    }

    made(): any {
        return this.till.made(() => new Named("title"));
    }

    async each(): Promise<void> {
        await this.till.each(async name => {
            await this.till.later();
            this.till.add(name);
        });
    }
}
''', [:])
        Till till = new Till()
        context.registerSingleton(Till, till)
        def clerk = getBean(context, "app.Clerk")

        when: "the function returns at once"
        def plain = clerk.plain().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "it has the propagated context of the method that called it"
        plain == "open"
        logged(till) == ["begin", "commit"]

        when: "it returns a promise"
        def waited = clerk.waiting().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the method goes on once the promise settled, and the context is there after each await"
        waited == "open open open"
        logged(till) == ["begin", "work", "commit"]

        when: "the promise is rejected"
        def failed = clerk.failing().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the method is thrown the error, and TypeScript catches it"
        failed == "no change"
        logged(till) == ["begin", "work", "rollback"]

        when:
        def listed = clerk.listed().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        listed == 2
        logged(till) == ["begin", "commit"]

        when: "a Java object is given to a name with overloads"
        def ordered = clerk.ordered().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the one that takes its type is called, although the engine makes any interface of it"
        ordered == "sorted name"

        when: "the function is declared to return a stage"
        def started = clerk.started().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "the method has the stage before it settles"
        started == "done"
        logged(till) == ["started", "settled"]

        and: "an object of a class is its Java object where the interface declares one of the interfaces of the class"
        clerk.made().class.simpleName == "Named"

        when: "the method takes nothing back"
        clerk.each().toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        logged(till) == ["a", "b", "end"]

        cleanup:
        context?.close()
    }

    void "a list of an enum is given to a Java object as a list of the constants"() {
        given:
        ApplicationContext context = buildContext('''
import { Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { Judge } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

export enum Team {
    BILLING = "billing",
    SUPPORT = "support"
}

@Prototype
export class Panel {
    constructor(@Parameter private readonly judge: Judge<Team>) {
    }

    ask(): string {
        return this.judge.judge(Team.BILLING, [Team.SUPPORT, Team.BILLING]);
    }
}
''')
        Judge judge = { subject, others -> "${subject.name()} among ${others*.name().join(' and ')}".toString() } as Judge

        expect:
        context.createBean(context.classLoader.loadClass("app.Panel"), [judge: judge]).ask() == "BILLING among SUPPORT and BILLING"

        cleanup:
        context.close()
    }

    void "a generator of an enum is read once where a Java object takes what can be iterated"() {
        given:
        java('''
package panels;

import java.util.Map;

public class Jury<T> {
    public String hear(Iterable<T> teams) {
        StringBuilder heard = new StringBuilder();
        for (T team : teams) {
            heard.append(((Enum<?>) team).name()).append(' ');
        }
        return heard.toString().trim();
    }

    public String count(Map<String, T> teams) {
        StringBuilder counted = new StringBuilder();
        teams.forEach((name, team) -> counted.append(name).append('=').append(((Enum<?>) team).name()).append(' '));
        return counted.toString().trim();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { Jury } from "java:panels";

export enum Team {
    BILLING = "billing",
    SUPPORT = "support"
}

function *teams(): Generator<Team> {
    yield Team.SUPPORT;
    yield Team.BILLING;
}

@Prototype
export class Panel {
    constructor(@Parameter private readonly jury: Jury<Team>) {
    }

    ask(): string {
        // the type of the parameter asks for more than a generator has, and Java needs no more than its items
        return [this.jury.hear(teams() as any), this.jury.hear(new Set([Team.BILLING])), this.jury.count(new Map([["a", Team.SUPPORT]]))].join();
    }
}
''')
        def jury = context.classLoader.loadClass("panels.Jury").getDeclaredConstructor().newInstance()

        expect:
        context.createBean(context.classLoader.loadClass("app.Panel"), [jury: jury]).ask() == "SUPPORT BILLING,BILLING,a=SUPPORT"

        cleanup:
        context.close()
    }

    void "types of a package whose name does not start with a letter are named in the Java that is generated"() {
        given:
        java('''
package search._types.query;

public interface Variant {
    String kind();
}
''', '''
package search._types.query;

public class Refused extends Exception {
    public Refused(String message) {
        super(message);
    }
}
''', '''
package search._types.query;

public class MatchQuery {
    private final String field;

    private MatchQuery(String field) {
        this.field = field;
    }

    public String field() {
        return field;
    }

    public static MatchQuery of(java.util.function.Function<Builder, MatchQuery> made) {
        return made.apply(new Builder());
    }

    public static class Builder {
        public MatchQuery field(String field) {
            return new MatchQuery(field);
        }
    }
}
''', '''
package search;

import io.micronaut.core.annotation.Blocking;
import java.util.List;
import search._types.query.MatchQuery;
import search._types.query.Refused;
import search._types.query.Variant;

public class Client {
    @Blocking
    public String search(MatchQuery query, Variant variant) throws Refused {
        if (query.field().isEmpty()) {
            throw new Refused("No field");
        }
        return query.field() + " " + variant.kind();
    }

    @Blocking
    public int count(MatchQuery[] queries, List<MatchQuery> more) {
        return queries.length + more.size();
    }
}
''')
        ApplicationContext context = buildContext('''
import { Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { Client } from "java:search";
import { MatchQuery, Variant } from "java:search._types.query";

@Prototype
export class Movies implements Variant {
    constructor(@Parameter private readonly client: Client) {
    }

    kind(): string {
        return "movie";
    }

    async find(field: string): Promise<string> {
        const query = MatchQuery.of((m: MatchQuery.Builder) => m.field(field));
        return `${await this.client.search(query, () => "match")} ${await this.client.count([query, query], [query])}`;
    }

    fields(queries: MatchQuery[], first: MatchQuery): string {
        return [first, ...queries].map(query => query.field()).join();
    }

    same(query: MatchQuery): MatchQuery {
        return query;
    }
}
''')
        def client = context.classLoader.loadClass("search.Client").getDeclaredConstructor().newInstance()
        def movies = context.createBean(context.classLoader.loadClass("app.Movies"), [client: client])
        def query = context.classLoader.loadClass('search._types.query.MatchQuery$Builder').getDeclaredConstructor().newInstance().field("title")

        expect:
        movies.find("title").toCompletableFuture().get(10, TimeUnit.SECONDS) == "title match 3"
        movies.kind() == "movie"
        movies.fields([query], query) == "title,title"
        movies.same(query).is(query)

        cleanup:
        context.close()
    }

    void "whole numbers are given to a Java object as the numbers its collections hold"() {
        given:
        java('''
package scales;

import io.micronaut.core.annotation.Blocking;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public interface Scale {
    @Blocking
    String doubles(List<Double> values);

    String longs(Map<String, Long> values);

    @Blocking
    String integers(Iterable<Integer> values);

    static String sum(List<Double> values) {
        double sum = 0;
        for (Double value : values) {
            sum += value;
        }
        return String.valueOf(sum);
    }

    class Exact implements Scale {
        @Override
        public String doubles(List<Double> values) {
            return Scale.sum(values);
        }

        @Override
        public String longs(Map<String, Long> values) {
            return values.entrySet().stream().map(entry -> entry.getKey() + entry.getValue().longValue()).collect(Collectors.joining());
        }

        @Override
        public String integers(Iterable<Integer> values) {
            int sum = 0;
            for (Integer value : values) {
                sum += value;
            }
            return String.valueOf(sum);
        }
    }
}
''')
        ApplicationContext context = buildContext('''
import { Parameter, Prototype } from "java:io.micronaut.context.annotation";
import { DoubleStream } from "java:java.util.stream";
import { Scale } from "java:scales";

@Prototype
export class Weights {
    constructor(@Parameter private readonly scale: Scale) {
    }

    async ask(): Promise<string> {
        return [await this.scale.doubles([1, 2.5, 5]), this.scale.longs(new Map([["a", 7]])), await this.scale.integers([1, 2]),
            Scale.sum(DoubleStream.of(1, 5, 10).boxed().toList())].join();
    }
}
''')
        def scale = context.classLoader.loadClass('scales.Scale$Exact').getDeclaredConstructor().newInstance()

        expect:
        context.createBean(context.classLoader.loadClass("app.Weights"), [scale: scale]).ask().toCompletableFuture().get(10, TimeUnit.SECONDS) == "8.5,a7,3,16.0"

        cleanup:
        context.close()
    }

    void "a method that a public class has from one that is not public is called on it"() {
        given:
        java('''
package builders;

public class ChatModel {
    private final String described;

    ChatModel(String described) {
        this.described = described;
    }

    public String describe() {
        return described;
    }

    public static class ChatModelBuilder extends BaseChatModel.Builder<ChatModel, ChatModelBuilder> {
        public ChatModel build() {
            return new ChatModel(name + " " + temperature);
        }
    }
}

abstract class BaseChatModel {
    public abstract static class Builder<M, B extends Builder<M, B>> extends Common<B> {
        protected double temperature;

        public B temperature(double temperature) {
            this.temperature = temperature;
            return self();
        }
    }
}

abstract class Common<B> {
    protected String name;

    public B name(String name) {
        this.name = name;
        return self();
    }

    @SuppressWarnings("unchecked")
    protected B self() {
        return (B) this;
    }
}
''')
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { StringBuilder } from "java:java.lang";
import { ChatModel } from "java:builders";

@Singleton
export class Models {
    describe(): string {
        return new ChatModel.ChatModelBuilder().name("small").temperature(0.5).build().describe();
    }

    length(): number {
        return new StringBuilder("small").length();
    }
}
''')
        def models = getBean(context, "app.Models")

        expect:
        models.describe() == "small 0.5"
        models.length() == 5

        cleanup:
        context.close()
    }

    private static List<String> logged(Till till) {
        List<String> entries = List.copyOf(till.log())
        till.log().clear()
        return entries
    }
}
