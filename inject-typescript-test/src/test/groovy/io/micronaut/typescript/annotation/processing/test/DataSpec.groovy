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
import io.micronaut.context.typescript.JsDataObject
import io.micronaut.context.typescript.JsDataCopy
import io.micronaut.context.typescript.JsEventLoop
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.typescript.annotation.processing.test.fixture.Store
import io.micronaut.typescript.annotation.processing.test.fixture.Untyped
import io.micronaut.typescript.annotation.processing.test.fixture.annotations.OnField
import io.micronaut.typescript.compiler.TypeScriptCompilationException

import reactor.core.publisher.Flux

import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * TypeScript classes whose objects are data: the Java type the build writes for one, its introspection, and how an
 * object is copied as it passes between Java and JavaScript.
 */
class DataSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String BOOKS = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export abstract class Medium {
    constructor(readonly title: string) {
    }

    abstract length(): number;
}

@Introspected
export class Film extends Medium {
    constructor(title: string, readonly minutes: int) {
        super(title);
    }

    length(): number {
        return this.minutes;
    }
}

@Introspected
export class Short extends Film {
    constructor(title: string, minutes: int, readonly kind: string) {
        super(title, minutes);
    }
}

@Introspected
export class Book extends Medium {
    tags: string[] = [];
    note: string | null = null;
    readonly slug: string;
    private opened = 0;

    constructor(title: string, public pages: int) {
        super(title);
        this.slug = title.toLowerCase().replaceAll(" ", "-");
    }

    length(): number {
        return this.pages;
    }

    describe(): string {
        this.opened++;
        return `${this.title} (${this.pages} pages) ${this.tags.join(",")} #${this.opened}`;
    }
}

@Introspected
export class Shelf {
    constructor(readonly name: string, readonly books: Book[]) {
    }
}

@Singleton
export class Library {
    newest(): Book {
        const book = new Book("Dune Messiah", 256);
        book.tags.push("sf");
        return book;
    }

    describe(book: Book): string {
        return `${book instanceof Book} ${book.slug} ${book.describe()}`;
    }

    all(): Book[] {
        return [new Book("Dune", 412), new Book("Emma", 474)];
    }

    titles(books: Book[]): string[] {
        return books.map(book => book.title.toUpperCase());
    }

    async later(title: string): Promise<Book> {
        await Promise.resolve();
        return new Book(title, 1);
    }

    byTitle(): Map<string, Book> {
        return new Map(this.all().map(book => [book.title, book]));
    }

    index(): Record<string, Book> {
        return { first: new Book("Dune", 412) };
    }

    shelf(shelf: Shelf | null): Shelf {
        return new Shelf((shelf?.name ?? "new") + "!", [...(shelf?.books ?? []), new Book("Persuasion", 249)]);
    }

    media(): Medium[] {
        return [new Book("Dune", 412), new Film("Dune", 155), new Short("Dune", 9, "trailer")];
    }

    longest(media: Medium[]): Medium {
        return media.reduce((longest, medium) => medium.length() > longest.length() ? medium : longest);
    }
}
'''

    void "Jackson Databind creates an object by its constructor"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

export enum Level {
    EASY = "easy",
    HARD = "hard"
}

@Introspected
export class Speaker {
    constructor(readonly name: string) {
    }
}

@Introspected
export class Talk {
    room: string | null = null;

    constructor(readonly title: string, readonly level: Level, readonly speakers: Speaker[], @JsonProperty("length") readonly minutes: int, readonly track: string = "main") {
    }
}

@Introspected
export class Plain {
    name: string | null = null;
}
''')
        def mapper = new com.fasterxml.jackson.databind.ObjectMapper()

        when:
        def talk = mapper.readValue('{"title":"Loops","level":"hard","speakers":[{"name":"Ada"}],"length":45,"room":"A1"}', loader.loadClass("app.Talk"))

        then:
        talk.title == "Loops"
        talk.level.name() == "HARD"
        talk.speakers*.name == ["Ada"]
        talk.minutes == 45
        talk.room == "A1"

        and: "a class whose constructor takes nothing needs no annotation"
        mapper.readValue('{"name":"x"}', loader.loadClass("app.Plain")).name == "x"
    }

    void "the objects of an introspected class are data, with an introspection of the Java type"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Book", BOOKS)

        then: "the properties are the fields that are neither private nor static"
        introspection.propertyNames as List == ["title", "tags", "note", "slug", "pages"]
        introspection.constructorArguments*.name == ["title", "pages"]
        introspection.getRequiredProperty("pages", int).type == int
        introspection.getRequiredProperty("note", String).isNullable()

        and: "what the class declares readonly cannot be set"
        introspection.getRequiredProperty("slug", String).isReadOnly()
        introspection.getRequiredProperty("title", String).isReadOnly()
        !introspection.getRequiredProperty("tags", List).isReadOnly()
        introspection.getRequiredProperty("tags", List).asArgument().firstTypeVariable.get().type == String

        when:
        def book = introspection.instantiate("Dune", 412)
        introspection.getRequiredProperty("tags", List).set(book, ["sf"])

        then: "the Java type keeps the values, and runs no JavaScript"
        book instanceof JsDataObject
        book.title == "Dune"
        book.pages == 412
        book.tags == ["sf"]
        book.note == null
    }

    void "objects that never change are equal to Java if they hold the same"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Id {
    constructor(readonly value: int, readonly tags: string[], readonly bytes: Uint8Array, private readonly region: string | null) {}

    static hashCode(): int { return 7; }

    static toString(): string { return "Id"; }
}

@Introspected
export class NamedId extends Id {
    constructor(value: int, readonly name: string) { super(value, [], new Uint8Array(), null); }
}

@Introspected
export class CountedId extends Id {
    count: int = 0;
    constructor(value: int) { super(value, [], new Uint8Array(), null); }
}

@Introspected
export class Draft {
    constructor(public title: string) {}
}

@Introspected
export class Code {
    constructor(readonly text: string) {}

    equals(other: unknown): boolean { return (other as Code).text.toLowerCase() === this.text.toLowerCase(); }

    hashCode(): int { return this.text.length; }
}

@Singleton
export class Ids {
    id(value: int, tag: string, region: string | null): Id { return new Id(value, [tag], new Uint8Array([1, 2]), region); }

    named(name: string): NamedId { return new NamedId(1, name); }

    counted(): CountedId { return new CountedId(1); }

    draft(): Draft { return new Draft("a"); }

    code(text: string): Code { return new Code(text); }
}
''')
        def ids = context.getBean(context.classLoader.loadClass("app.Ids"))

        expect: "each call copies another object"
        !ids.id(1, "a", "eu").is(ids.id(1, "a", "eu"))
        ids.id(1, "a", "eu").equals(ids.id(1, "a", "eu"))
        ids.id(1, "a", "eu").hashCode() == ids.id(1, "a", "eu").hashCode()
        [(ids.id(1, "a", null)): "kept"].get(ids.id(1, "a", null)) == "kept"

        and: "every field counts, one that the class keeps to itself too"
        !ids.id(1, "a", "eu").equals(ids.id(2, "a", "eu"))
        !ids.id(1, "a", "eu").equals(ids.id(1, "b", "eu"))
        !ids.id(1, "a", "eu").equals(ids.id(1, "a", "us"))
        !ids.id(1, "a", "eu").equals(null)
        !ids.id(1, "a", "eu").equals("a")

        and: "the class counts, with what it adds"
        ids.named("a").equals(ids.named("a"))
        !ids.named("a").equals(ids.named("b"))
        !ids.named("a").equals(ids.counted())

        and: "what changes is only equal to itself"
        !ids.counted().equals(ids.counted())
        ids.counted().with { it.equals(it) && it.hashCode() == System.identityHashCode(it) }
        !ids.draft().equals(ids.draft())

        and: "a class can say it itself"
        ids.code("AB").equals(ids.code("ab"))
        ids.code("AB").hashCode() == 2

        cleanup:
        context.close()
    }

    void "the decorators of a field are the annotations of the property"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Parcel", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Named } from "java:jakarta.inject";

@Introspected
export class Parcel {
    @Named("tracking")
    code: string = "";

    weight?: number;

    constructor(@Named("to") readonly destination: string) {
    }
}

@Introspected
export class Crate extends Parcel {
    constructor(destination: string, public parcels: Parcel[]) {
        super(destination);
    }
}
''')

        then:
        introspection.getRequiredProperty("code", String).stringValue("jakarta.inject.Named").get() == "tracking"
        introspection.getRequiredProperty("destination", String).stringValue("jakarta.inject.Named").get() == "to"
        introspection.constructorArguments[0].annotationMetadata.stringValue("jakarta.inject.Named").get() == "to"
        introspection.getRequiredProperty("weight", Double).isNullable()

        when: "a data class extends another"
        def crate = introspection.beanType.classLoader.loadClass("app.Crate").newInstance("Oslo", [introspection.instantiate("Bergen")])

        then: "it has the properties of both, and its constructor keeps the ones it is given"
        introspection.beanType.isInstance(crate)
        crate.destination == "Oslo"
        crate.parcels*.destination == ["Bergen"]
    }

    void "an annotation of fields is written on a parameter of the constructor that declares a property"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Ticket", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { OnField } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";

@Introspected
export class Ticket {
    constructor(@OnField public id: string, @OnField("seat") readonly place: string, @OnField({ value: "row" }) public row: string) {
    }
}
''')

        then: "it is an annotation of the property, as one on a component of a record is"
        introspection.getRequiredProperty("id", String).hasAnnotation(OnField)
        introspection.getRequiredProperty("place", String).stringValue(OnField).get() == "seat"
        introspection.getRequiredProperty("row", String).stringValue(OnField).get() == "row"

        when: "it is written on a parameter of a method, which declares no field"
        buildBeanIntrospection("app", "Ticket", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { OnField } from "java:io.micronaut.typescript.annotation.processing.test.fixture.annotations";

@Introspected
export class Ticket {
    constructor(public id: string) {
    }

    moved(@OnField place: string): string {
        return place;
    }
}
''')

        then: "the compiler refuses it, as Java does"
        TypeScriptCompilationException refused = thrown()
        refused.message.contains("TS1239")
    }

    void "the Java type of a data class is a bean, with the conversions the build worked out"() {
        when:
        Map<String, String> sources = buildStubSources("app", BOOKS)
        String source = sources["app.Book"]

        then: "a getter for each property, and a setter for each that is not readonly"
        source.contains("public class Book extends Medium")
        sources["app.Medium"].contains("public abstract class Medium implements JsDataObject")
        sources["app.Medium"].contains("public String getTitle()")
        source.contains('@JsonCreator\n  public Book(@JsonProperty("title") String title, @JsonProperty("pages") int pages)')
        source.contains("public String getSlug()")
        source.contains("public void setPages(int pages)")
        !source.contains("setTitle")
        !source.contains("setSlug")

        and: "a field the class keeps to itself is kept and has neither, and a method runs on a JavaScript object created from the copy"
        source.contains("protected Double opened = 0.0d;")
        !source.contains("getOpened")
        source.contains('JsRuntime.data(this, "/app/source.js", "Book").call("describe", java.lang.String.class, new Object[]{})')
        source.contains("public void readPolyglotValue(Value object, JsAssignedProperties assigned)")
        sources["app.Medium"].contains("public abstract double length();")

        and: "a JavaScript object is read by the type of each property, constructor arguments first"
        source.contains("public static Book fromPolyglotValue(Value value)")
        source.contains("micronautConverter1 = JsConversions.listOf(JsConversions.STRING)")
        source.contains('JsConversions.asInt(value.getMember("pages"))')
        source.contains('copy.slug = (String) Book.micronautConverter3.convert(value.getMember("slug"))')

        and: "the JavaScript object is created by the constructor of the class, and what is readonly is left to it"
        source.contains("public Value asPolyglotValue(JsEventLoop loop)")
        source.contains('loop.exported("/app/source.js", "Book").newInstance(new Object[]{this.title,this.pages})')
        source.contains('object.putMember("tags", JsConversions.copyToJs(loop, this.tags))')
        !source.contains('putMember("slug"')

        and: "a bean tells the run time how the class is given to a Java method"
        sources["app.BookTargetTypeMapping"].contains("public final class BookTargetTypeMapping implements JsClassMapping<Book>")
        sources["app.BookTargetTypeMapping"].contains("return Book.fromPolyglotValue(value);")

        and: "a method that returns data names the conversion, and one that takes a list of it has the list copied"
        sources["app.Library"].contains('micronautConverter1 = JsConversions.listOf(($mnValue) -> Book.fromPolyglotValue($mnValue))')
        sources["app.Library"].contains('this.micronautJsBean.call("titles", Library.micronautConverter2, new Object[]{JsBean.copied(books, "L(.)")})')
    }

    void "the lists of a data class are copied whatever their length, with what is null in them"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Word {
    constructor(readonly text: string) {
    }
}

@Introspected
export class Page {
    constructor(readonly tags: (string | null)[], readonly words: (Word | null)[]) {
    }
}

@Singleton
export class Pages {
    page(count: number): Page {
        const tags: (string | null)[] = [];
        const words: (Word | null)[] = [];
        for (let i = 0; i < count; i++) {
            tags.push(i === 1 ? null : "t" + i);
            words.push(i === 1 ? null : new Word("w" + i));
        }
        return new Page(tags, words);
    }
}
''')
        def pages = getBean(context, "app.Pages")
        JsEventLoop loop = eventLoops(context).loops()[0]

        expect: "a list of every length the function has a way for: none, one to four, and more"
        (0..7).every { int count ->
            def page = loop.submit { pages.page(count) }.get(5, TimeUnit.SECONDS)
            List<String> tags = (0..<count).collect { it == 1 ? null : "t" + it }
            page.tags == tags && page.tags instanceof ArrayList && page.words.size() == count && page.words instanceof ArrayList &&
                (0..<count).every { it == 1 ? page.words[it] == null : page.words[it].text == "w" + it }
        }

        cleanup:
        context?.close()
    }

    void "JavaScript makes the Java copy of a data class whose constructor is given every property (D39), as Java would"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";

@Introspected
export class Rating {
    constructor(readonly score: long, readonly count: int) {
    }
}

@Introspected
export class Item {
    constructor(readonly id: long, readonly name: string | null, readonly ratio: number, readonly active: boolean,
                readonly tags: string[] | null, readonly rating: Rating | null, readonly ratings: Rating[]) {
    }
}

@Introspected
export class Special extends Item {
    constructor(readonly note: string) {
        super(1, "special", 0.5, true, [], null, []);
    }
}

@Introspected
export class Basket {
    constructor(readonly items: Item[], readonly first: Item | null) {
    }
}

@Singleton
export class Items {
    basket(): Basket {
        const special = new Special("in a basket");
        return new Basket([this.item(), special, null as unknown as Item], special);
    }

    item(): Item {
        return new Item(7, "seven", 0.25, true, ["a", "b"], new Rating(9, 2), [new Rating(1, 1), new Rating(2, 3)]);
    }

    sparse(): Item {
        const item = new Item(1, "x", 1, true, null, null, []);
        Object.assign(item, { id: undefined, name: undefined, ratio: undefined, active: undefined });
        return item;
    }

    special(): Item {
        return new Special("noted");
    }

    wrongType(): Item {
        const item = new Item(1, "x", 1, true, [], null, []);
        Object.assign(item, { name: 42 });
        return item;
    }

    wrongElement(): Item {
        const item = new Item(1, "x", 1, true, [], null, []);
        Object.assign(item, { tags: ["a", 3] });
        return item;
    }
}
''')
        def items = getBean(context, "app.Items")
        Class<?> itemType = items.class.classLoader.loadClass("app.Item")
        JsEventLoop loop = eventLoops(context).loops()[0]
        Closure onLoop = { Closure call -> loop.submit { call() }.get(5, TimeUnit.SECONDS) }

        expect: "the classes JavaScript copies have the function, the class that extends one is copied by Java"
        itemType.getDeclaredFields()*.name.contains("micronautDataCopy")
        items.class.classLoader.loadClass("app.Rating").getDeclaredFields()*.name.contains("micronautDataCopy")
        !items.class.classLoader.loadClass("app.Special").getDeclaredFields()*.name.contains("micronautDataCopy")

        and: "a class that holds nothing but values is made by one call, and one that holds a list of objects is not"
        items.class.classLoader.loadClass("app.Rating").getDeclaredMethods()*.name.containsAll(["micronautFlat", "micronautInto"])
        !itemType.getDeclaredMethods()*.name.contains("micronautFlat")

        when: "an object of the class is copied on its loop"
        def item = onLoop { items.item() }

        then: "every property is the Java value of the declared type, data and lists of data among them"
        itemType.isInstance(item)
        item.id == 7L
        item.name == "seven"
        item.ratio == 0.25d
        item.active
        item.tags == ["a", "b"]
        item.tags instanceof ArrayList
        item.rating.score == 9L
        item.rating.count == 2
        item.ratings*.score == [1L, 2L]

        when: "properties that are undefined"
        def sparse = onLoop { items.sparse() }

        then: "are what Java reads for nothing"
        sparse.id == 0L
        sparse.name == null
        sparse.ratio == 0d
        !sparse.active
        sparse.tags == null
        sparse.rating == null

        when: "an object of a class that extends it"
        def special = onLoop { items.special() }

        then: "is copied as that class"
        special.class.simpleName == "Special"
        special.note == "noted"
        special.name == "special"

        when: "nested data, and a list of it, holds an object of the class and one of a class that extends it"
        def basket = onLoop { items.basket() }

        then: "each is copied as the class it is, the one by the function of its class, the other by Java"
        items.class.classLoader.loadClass("app.Basket").getDeclaredFields()*.name.contains("micronautDataCopy")
        basket.items*.getClass()*.simpleName == ["Item", "Special", null]
        basket.items[0].ratings*.score == [1L, 2L]
        basket.items[1].note == "in a basket"
        basket.first.class.simpleName == "Special"
        basket.first.note == "in a basket"

        when: "a property holds a value of another type"
        onLoop { items.wrongType() }

        then: "the copy fails as it does without the function"
        thrown(Exception)

        when: "an array of strings holds something else"
        onLoop { items.wrongElement() }

        then:
        thrown(Exception)

        when: "the thread is no event loop"
        def elsewhere = items.item()

        then: "the copy is the same"
        elsewhere.name == "seven"
        elsewhere.ratings*.count == [1, 3]

        cleanup:
        context?.close()
    }

    // An Item whose constructor nothing can read, and objects that say of themselves that they are others
    private static final String KINDS = '''
@Introspected
export class Labelled {
    constructor(readonly label: string, readonly item: Item) {
    }
}

@Introspected
export class Page {
    constructor(readonly items: Item[], readonly first: Item | null, readonly labelled: Labelled[]) {
    }
}

const unreadable = { get() { throw new Error("the constructor was read"); }, configurable: true };
Object.defineProperty(Item.prototype, "constructor", unreadable);

function having(object: any, constructor: unknown): Item {
    return Object.defineProperty(object, "constructor", { value: constructor });
}

// a class as JavaScript was written before it had any, which has the constructor of what it extends
function Older(this: any, name: string) {
    this.name = name;
    this.size = 7;
}
Older.prototype = Object.create(Item.prototype);

const kinds: Record<string, () => Item> = {
    item: () => new Item("one", 1),
    ownConstructor: () => having(new Item("own", 2), "something else"),
    ownGetter: () => Object.defineProperty(new Item("getter", 8), "constructor", unreadable),
    proxied: () => new Proxy(new Item("proxied", 3), {}),
    inherits: () => Object.create(new Item("inherited", 4)),
    plain: () => ({ name: "plain", size: 5 }),
    saysItIs: () => having({ name: "says", size: 6 }, Item),
    olderClass: () => new (Older as any)("older"),
    // EXTENDED
};

@Singleton
export class Items {
    one(kind: string): Item {
        return kinds[kind]();
    }

    labelled(kind: string): Labelled {
        return new Labelled("held", kinds[kind]());
    }

    page(kind: string): Page {
        return new Page([new Item("before", 0), kinds[kind](), new Item("after", 0)], kinds[kind](), [new Labelled("listed", kinds[kind]())]);
    }
}
'''

    private static final String ITEM = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Item {
    constructor(readonly name: string, readonly size: int) {
    }
}
'''

    // a class that extends Item, and one that says it is Item
    private static final String EXTENDED = '''
@Introspected
export class Special extends Item {
    constructor(readonly note: string) {
        super("special", 1);
    }
}

@Introspected
export class Unnamed extends Item {
    constructor(readonly note: string) {
        super("unnamed", 9);
    }
}
Reflect.deleteProperty(Unnamed.prototype, "constructor");
'''

    private static final String EXTENDED_KINDS = '''extended: () => new Special("noted"),
    extendedSaysItIsNot: () => having(new Special("noted"), Item),
    extendedUnnamed: () => new Unnamed("noted")'''

    void "an object is copied as what it is, whatever it says its constructor is: #kind, #classes"() {
        given:
        ApplicationContext context = buildContext(extended
            ? ITEM + EXTENDED + KINDS.replace("// EXTENDED", EXTENDED_KINDS)
            : ITEM + KINDS)
        def items = getBean(context, "app.Items")
        JsEventLoop loop = eventLoops(context).loops()[0]
        def call = { String method -> loop.submit { items."$method"(kind) }.get(5, TimeUnit.SECONDS) }
        def item = call("one")
        def labelled = call("labelled")
        def page = call("page")

        expect: "by itself, held by another object, and in a list"
        [item, labelled.item, page.items[1], page.first, page.labelled[0].item].every {
            it.class.simpleName == type && it.name == name && it.size == size && (type == "Item" || it.note == "noted")
        }
        page.items*.name == ["before", name, "after"]
        labelled.label == "held"

        cleanup:
        context?.close()

        where:
        [[kind, type, name, size], extended] << [[
            ["item", "Item", "one", 1],
            ["ownConstructor", "Item", "own", 2],
            ["ownGetter", "Item", "getter", 8],
            ["proxied", "Item", "proxied", 3],
            // no object of the class: Java makes one of what it reads of them
            ["inherits", "Item", "inherited", 4],
            ["plain", "Item", "plain", 5],
            ["saysItIs", "Item", "says", 6],
            ["olderClass", "Item", "older", 7],
            ["extended", "Special", "special", 1],
            ["extendedSaysItIsNot", "Special", "special", 1],
            ["extendedUnnamed", "Unnamed", "unnamed", 9]
        ], [true, false]].combinations().findAll { it[1] || it[0][1] == "Item" }
        classes = extended ? "with classes that extend its class" : "where nothing extends its class"
    }

    void "a class is not asked what its objects are, as it may say otherwise: #classes"() {
        given: "a class whose Symbol.hasInstance fails"
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Guarded {
    constructor(readonly name: string) {
    }
}
''' + (extended ? '''
@Introspected
export class Extended extends Guarded {
    constructor(name: string, readonly note: string) {
        super(name);
    }
}
''' : "") + '''
Object.defineProperty(Guarded, Symbol.hasInstance, { value() { throw new Error("the class was asked"); } });

@Introspected
export class Holder {
    constructor(readonly held: Guarded, readonly all: Guarded[]) {
    }
}

@Singleton
export class Guards {
    one(): Guarded {
        return new Guarded("one");
    }

    all(): Guarded[] {
        return [new Guarded("a"), new Guarded("b")];
    }

    holder(): Holder {
        return new Holder(new Guarded("held"), [new Guarded("c")]);
    }

    holders(): Holder[] {
        return [new Holder(new Guarded("listed"), [new Guarded("d")])];
    }
}
''')
        def guards = getBean(context, "app.Guards")
        JsEventLoop loop = eventLoops(context).loops()[0]
        def call = { String method -> loop.submit { guards."$method"() }.get(5, TimeUnit.SECONDS) }

        expect: "by itself, in a list, and held by another object"
        call("one").name == "one"
        call("all")*.name == ["a", "b"]
        with(call("holder")) {
            held.name == "held"
            all*.name == ["c"]
        }
        call("holders")*.held*.name == ["listed"]
        call("holders")[0].all*.name == ["d"]

        cleanup:
        context?.close()

        where:
        extended << [false, true]
        classes = extended ? "with a class that extends it" : "where nothing extends it"
    }

    void "a function that copies by the Java types it is given needs nothing else of the run time"() {
        given: "a class with a function as the build wrote it before the functions shared anything"
        ApplicationContext context = buildContext(ITEM + KINDS)
        def items = getBean(context, "app.Items")
        ClassLoader loader = items.class.classLoader
        Class<?> labelled = loader.loadClass("app.Labelled")
        Class<?> item = loader.loadClass("app.Item")
        String module = labelled.micronautDataCopy.module
        JsDataCopy written = new JsDataCopy(module, "Labelled", labelled, '''(function (Type, javaType, nested, ...c) {
  const copyOf = (i) => nested[i].static.micronautDataCopy.function();
  const lists = javaType.static.micronautDataCopy;
  return (v) => {
    if (Object.getPrototypeOf(v) !== Type.prototype || Object.getPrototypeOf(v.item) !== nested[0].static.micronautDataCopy.type().prototype) return null;
    const list = lists.copies(1);
    list.put(copyOf(0)(v.item));
    return new javaType.static(v.label, list.get(0));
  };
})''', [item] as Class<?>[])

        when:
        JsEventLoop loop = eventLoops(context).loops()[0]
        def copied = loop.submit {
            written.copy(loop.exported(module, "Labelled").newInstance("written", loop.exported(module, "Item").newInstance("held", 3)))
        }.get(5, TimeUnit.SECONDS)

        then:
        labelled.isInstance(copied)
        copied.label == "written"
        item.isInstance(copied.item)
        copied.item.name == "held"
        copied.item.size == 3

        cleanup:
        context?.close()
    }

    void "an object that is data is copied as it passes between Java and JavaScript"() {
        given:
        ApplicationContext context = buildContext(BOOKS)
        def library = getBean(context, "app.Library")
        Class<?> bookType = library.class.classLoader.loadClass("app.Book")
        Class<?> shelfType = library.class.classLoader.loadClass("app.Shelf")

        when: "the caller is a thread that is no event loop"
        def newest = library.newest()

        then: "it is handed a Java object, with everything the JavaScript object had"
        bookType.isInstance(newest)
        newest.title == "Dune Messiah"
        newest.pages == 256
        newest.slug == "dune-messiah"
        newest.tags == ["sf"]
        newest.tags instanceof ArrayList

        when: "a Java object is handed to TypeScript"
        def book = bookType.newInstance("Wolf Hall", 653)
        book.tags = ["history", "booker"]

        then: "it arrives as an object of the class, created by its constructor, with the methods of the class"
        library.describe(book) == "true wolf-hall Wolf Hall (653 pages) history,booker #1"

        and: "what TypeScript did to its copy stays there"
        library.describe(book) == "true wolf-hall Wolf Hall (653 pages) history,booker #1"

        and: "lists, maps and plain objects are copied with what they hold"
        library.all()*.title == ["Dune", "Emma"]
        library.all().every { bookType.isInstance(it) }
        library.titles([book, newest]) == ["WOLF HALL", "DUNE MESSIAH"]
        library.byTitle().keySet() as List == ["Dune", "Emma"]
        library.byTitle()["Emma"].pages == 474
        library.index()["first"].slug == "dune"

        and: "a promise settles with a copy"
        library.later("Later").toCompletableFuture().get(5, TimeUnit.SECONDS).slug == "later"

        when: "data holds data"
        def shelf = library.shelf(shelfType.newInstance("classics", [book]))

        then:
        shelf.name == "classics!"
        shelf.books*.title == ["Wolf Hall", "Persuasion"]
        library.shelf(null).books*.title == ["Persuasion"]

        when: "a class is declared, and an object of a class that extends it is what crosses"
        List media = library.media()

        then: "each is copied as the class it is, the most derived first"
        media*.class.simpleName == ["Book", "Film", "Short"]
        media[2].kind == "trailer"
        media[2].minutes == 9
        library.longest(media).class.simpleName == "Book"
        library.longest(media.drop(1)).title == "Dune"
        library.longest(media.drop(1)).minutes == 155

        when: "an object of JavaScript is given where Java expects the type"
        JsEventLoop loop = eventLoops(context).loops()[0]
        def given = loop.submit {
            loop.context().eval("js", "({ title: 'Given', pages: 3, tags: ['a'], unknown: true })").as(bookType)
        }.get(5, TimeUnit.SECONDS)

        then:
        bookType.isInstance(given)
        given.title == "Given"
        given.tags == ["a"]

        cleanup:
        context?.close()
    }

    void "data is given to a Java object and taken from it as the type arguments say"() {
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
}

@Singleton
export class Shop {
    constructor(private readonly store: Store<Book>) {
    }

    stock(title: string, pages: int): string {
        const saved = this.store.save(new Book(title, pages));
        return `${saved instanceof Book} ${saved.label()}`;
    }

    first(): string {
        const first = this.store.first();
        return `${first instanceof Book} ${first.label()}`;
    }

    labels(): string[] {
        const labels: string[] = [];
        for (const book of this.store.all()) {
            labels.push(book.label());
        }
        return labels;
    }

    find(index: int): string {
        const found = this.store.find(index);
        return found.isPresent() ? found.get().label() : "none";
    }

    async later(index: int): Promise<string> {
        return (await this.store.later(index)).label();
    }

    async load(index: int): Promise<string> {
        return (await this.store.load(index)).label();
    }

    count(): int {
        return this.store.size();
    }
}
''')
        // the bean is asked for with its type argument, as a repository of the class would be
        Store store = new Store()
        context.registerBeanDefinition(RuntimeBeanDefinition.builder(Argument.of(Store, context.classLoader.loadClass("app.Book")), { store } as Supplier)
            .singleton(true).build())
        def shop = getBean(context, "app.Shop")

        expect: "a JavaScript object given to a Java method that takes a type variable arrives as the Java type of its class"
        shop.stock("Dune", 412) == "true Dune (412)"
        shop.stock("Emma", 474) == "true Emma (474)"
        store.all()*.class.name == ["app.Book", "app.Book"]
        store.first().title == "Dune"

        and: "what Java returns is an object of the TypeScript class again, with its methods"
        shop.first() == "true Dune (412)"

        and: "in a list and in an optional too, which stay the Java types TypeScript was told of"
        shop.labels() == ["Dune (412)", "Emma (474)"]
        shop.find(1) == "Emma (474)"
        shop.find(7) == "none"

        and: "from a stage that is awaited, and from a blocking method"
        shop.later(1).toCompletableFuture().get(5, TimeUnit.SECONDS) == "Emma (474)"
        shop.load(0).toCompletableFuture().get(5, TimeUnit.SECONDS) == "Dune (412)"

        and: "a method that neither takes nor returns data is called as it is"
        shop.count() == 2

        cleanup:
        context?.close()
    }

    void "a Map of TypeScript is a Map when it comes back from Java, and an object used as a map is an object"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Catalogue {
    constructor(readonly prices: Map<string, number>, readonly labels: Record<string, string>, readonly groups: Map<string, string[]>[]) {
    }
}

@Singleton
export class Shop {
    make(): Catalogue {
        return new Catalogue(new Map([["tea", 3]]), { tea: "Tea" }, [new Map([["hot", ["tea", "cocoa"]]])]);
    }

    read(catalogue: Catalogue): string {
        return [catalogue.prices instanceof Map, catalogue.prices.get("tea"), catalogue.labels instanceof Map, catalogue.labels.tea,
            catalogue.groups[0].get("hot")?.join("+")].join(" ");
    }

    total(prices: Map<string, number>): number {
        let sum = 0;
        prices.forEach(price => sum += price);
        return sum;
    }
}
''')
        def shop = getBean(context, "app.Shop")

        when:
        def catalogue = shop.make()

        then: "Java has a map for each"
        catalogue.prices == [tea: 3.0d]
        catalogue.labels == [tea: "Tea"]
        catalogue.groups == [[hot: ["tea", "cocoa"]]]

        and: "TypeScript is handed back what it declared: a Map, an object, and a Map inside an array"
        shop.read(catalogue) == "true 3 false Tea tea+cocoa"

        and: "a parameter that is a Map is given one"
        shop.total([a: 1.0d, b: 2.5d]) == 3.5d

        cleanup:
        context.close()
    }

    void "Java calls the methods of a data class, and the copy keeps what the class keeps to itself"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Function as JavaFunction } from "java:java.util.function";
import type { int } from "micronaut";

@Introspected
export class Line {
    constructor(readonly name: string, readonly price: number, readonly quantity: int) {
    }

    total(): number {
        return this.price * this.quantity;
    }
}

@Introspected
export class Basket {
    lines: Line[] = [];
    note: string | null = null;
    private discount = 0;
    private fee = 1;

    constructor(readonly owner: string, private factor: number) {
    }

    static empty(owner: string): Basket {
        return new Basket(owner, 1);
    }

    add(line: Line): int {
        this.lines.push(line);
        return this.lines.length;
    }

    discounted(percent: number): void {
        this.discount = percent;
    }

    total(): number {
        const sum = this.lines.reduce((all, line) => all + line.total(), 0);
        return sum * (1 - this.discount / 100) * this.factor + this.fee;
    }

    async checkout(): Promise<string> {
        await Promise.resolve();
        this.note = "paid";
        return `${this.owner}: ${this.total()}`;
    }

    toString(): string {
        return `Basket of ${this.owner}`;
    }

    hashCode(): number {
        return 1;
    }
}

@Singleton
export class Till {
    open(owner: string): Basket {
        const basket = new Basket(owner, 2);
        basket.discounted(50);
        return basket;
    }

    ring(basket: Basket): number {
        return basket.total();
    }

    onLoop(basket: Basket, totalOf: JavaFunction<Basket, number>): number {
        return totalOf.apply(basket);
    }
}
''')
        def till = getBean(context, "app.Till")
        Class<?> basketType = till.class.classLoader.loadClass("app.Basket")
        Class<?> lineType = till.class.classLoader.loadClass("app.Line")

        when: "a method of a data class is called by a thread that is no event loop"
        def line = lineType.newInstance("tea", 4.0d, 2)

        then: "it runs on an object of the class that is created from the copy"
        line.total() == 8.0d

        when: "an object comes from TypeScript with fields the class keeps to itself"
        def basket = till.open("Ada")

        then: "the copy has them, and nothing of Java reads them"
        basketType.declaredFields*.name.containsAll(["discount", "fee", "factor"])
        !basketType.methods*.name.any { it in ["getDiscount", "getFee", "getFactor", "setDiscount"] }

        when: "a method assigns a property"
        def count = basket.add(line)

        then: "the copy has what it assigned"
        count == 1
        basket.lines.size() == 1
        basket.lines[0].name == "tea"

        and: "the private fields went to JavaScript and back with it"
        basket.total() == 9.0d
        till.ring(basket) == 9.0d

        when: "a method assigns a field the class keeps to itself"
        basket.discounted(25)

        then:
        basket.total() == 13.0d

        when: "a method goes on after it returned a promise"
        String receipt = basket.checkout().get(10, TimeUnit.SECONDS)

        then: "what it assigned by the time the promise settled is in the copy"
        receipt == "Ada: 13"
        basket.note == "paid"

        when: "the caller is an event loop"
        def onLoop = till.onLoop(basket, { it.total() + 0.5d } as java.util.function.Function)

        then: "the method runs there"
        onLoop == 13.5d

        and: "a static method is called on the class, and a method every Java object has is the one of TypeScript where it can be"
        basketType.empty("Bob").owner == "Bob"
        basket.toString() == "Basket of Ada"
        !basketType.declaredMethods*.name.contains("hashCode")

        when: "Java creates an object"
        def made = basketType.newInstance("Eve", 3.0d)
        made.add(lineType.newInstance("cocoa", 2.0d, 1))

        then: "a field it cannot set starts as the class starts it"
        made.total() == 7.0d

        cleanup:
        context.close()
    }

    void "what a method of a data class assigns later, or to a class the configuration is bound to, reaches the copy"() {
        given:
        ApplicationContext context = buildContext('''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Counter {
    count: int = 0;

    async *upTo(limit: int): AsyncGenerator<int> {
        while (this.count < limit) {
            this.count++;
            yield this.count;
        }
    }
}

@ConfigurationProperties("shop")
export class ShopConfiguration {
    name: string = "unnamed";

    rename(name: string): void {
        this.name = name;
    }
}

@Singleton
export class Front {
    constructor(private readonly configuration: ShopConfiguration) {
    }

    sign(): string {
        return this.configuration.name;
    }
}
''', ["shop.name": "Corner"])
        def front = getBean(context, "app.Front")
        def loops = eventLoops(context).loops()
        Closure<List> signs = { loops.collect { loop -> loop.submit { front.sign() }.get(5, TimeUnit.SECONDS) } }
        def counter = context.classLoader.loadClass("app.Counter").newInstance()

        expect: "an async generator runs as its items are asked for, and the copy has what it assigned with each item"
        Flux.from(counter.upTo(3)).map { [it, counter.count] }.collectList().block() == [[1, 1], [2, 2], [3, 3]]
        counter.count == 3

        and: "every loop has its copy of the configuration"
        signs() == ["Corner", "Corner"]

        when: "Java calls a method of the class the configuration is bound to"
        def configuration = context.getBean(context.classLoader.loadClass("app.ShopConfiguration"))
        configuration.rename("Market")

        then: "the bean has what the method assigned, and so has the copy of every loop"
        configuration.name == "Market"
        signs() == ["Market", "Market"]

        cleanup:
        context?.close()
    }

    void "a Map behind a type variable goes back to TypeScript as the Map it was"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Box<T> {
    constructor(readonly value: T) {
    }
}

@Introspected
export class Labels {
    constructor(readonly byName: Record<string, string>) {
    }
}

@Singleton
export class Packer {
    keyed(): Box<Map<string, number>> {
        return new Box(new Map([["tea", 3]]));
    }

    plain(): Box<Record<string, number>> {
        return new Box({ tea: 3 });
    }

    names(): Box<Map<string, string>> {
        return new Box(new Map([["tea", "Tea"]]));
    }

    kind(box: Box<unknown>): string {
        return box.value instanceof Map ? `map ${box.value.get("tea")}` : `${typeof box.value} ${(box.value as Record<string, number>).tea}`;
    }

    labelled(labels: Labels): string {
        return labels.byName instanceof Map ? "map" : `object ${labels.byName.tea}`;
    }
}
''')
        def packer = getBean(context, "app.Packer")

        when:
        def keyed = packer.keyed()
        def plain = packer.plain()

        then: "Java has a map for both"
        keyed.value == [tea: 3]
        plain.value == [tea: 3]

        and: "the source declares neither where the object goes back, and each is what it was"
        packer.kind(keyed) == "map 3"
        packer.kind(plain) == "object 3"

        and: "where the source declares an object used as a map, a map that was a Map is one"
        packer.labelled(context.classLoader.loadClass("app.Labels").newInstance(packer.names().value)) == "object Tea"

        cleanup:
        context?.close()
    }

    void "a method of a data class is an element of the class, with its annotations"() {
        given:
        String source = '''\
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

@Introspected
export class Line {
    constructor(readonly price: number, readonly quantity: int) {
    }

    @Executable
    total(): number {
        return this.price * this.quantity;
    }

    getPrice(): number {
        return 0;
    }

    static free(): Line {
        return new Line(0, 1);
    }
}
'''

        when:
        List<String> methods = buildClassElement("app", source, "Line") { element ->
            element.getEnclosedElements(io.micronaut.inject.ast.ElementQuery.ALL_METHODS)
                .collect { "${it.name} ${it.static} ${it.hasAnnotation('io.micronaut.context.annotation.Executable')}".toString() }
        }
        BeanIntrospection introspection = buildBeanIntrospection("app", "Line", source)

        then: "the methods Java can call are elements, and one named like the getter of a property is none"
        methods.sort() == ["free true false", "total false true"]

        and: "a method marked as executable is a method of the introspection"
        introspection.beanMethods*.name == ["total"]
    }

    void "a controller takes and returns data as JSON"() {
        given:
        ApplicationContext context = buildContext('''\
import { Body, Controller, Get, Post } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Book {
    tags: string[] = [];
    readonly slug: string;

    constructor(readonly title: string, readonly pages: int) {
        this.slug = title.toLowerCase().replaceAll(" ", "-");
    }
}

@Controller("/books")
export class BookController {
    private readonly books: Book[] = [];

    @Post("/")
    save(@Body book: Book): Book {
        book.tags.push("saved");
        this.books.push(book);
        return book;
    }

    @Get("/")
    list(): Book[] {
        return this.books;
    }

    @Get("/{title}")
    async find(title: string): Promise<Book | null> {
        return this.books.find(book => book.title === title) ?? null;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        CompiledIntrospections.register(context)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()

        when:
        Map saved = client.retrieve(HttpRequest.POST("/books", [title: "Wolf Hall", pages: 653, tags: ["history"]]), Map)

        then: "the body became an object of the class, and the answer is that object as JSON"
        saved == [tags: ["history", "saved"], slug: "wolf-hall", title: "Wolf Hall", pages: 653]

        and:
        client.retrieve(HttpRequest.GET("/books"), Argument.listOf(Map)) == [saved]
        client.retrieve(HttpRequest.GET("/books/Wolf%20Hall"), Map) == saved

        cleanup:
        client?.close()
        context?.close()
    }

    void "a Java method that declares no type is handed an object of a data class as the Java type of the class"() {
        given:
        ApplicationContext context = buildContext('''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { Untyped } from "java:io.micronaut.typescript.annotation.processing.test.fixture";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string, readonly pages: int) {
    }
}

@Introspected
export class Novel extends Book {
    constructor(title: string, pages: int, readonly hero: string) {
        super(title, pages);
    }
}

export class Lost extends Error {
    constructor(readonly title: string) {
        super(`lost `);
    }
}

class Scrap {
    constructor(readonly text: string) {
    }
}

@Singleton
export class Desk {
    constructor(private readonly untyped: Untyped) {
    }

    types(): string[] {
        return [
            this.untyped.typeOf(new Book("Dune", 412)),
            this.untyped.typeOf(new Novel("Emma", 474, "Emma")),
            this.untyped.typeOf(new Lost("Ulysses")),
            this.untyped.typeOf(new Scrap("a note")),
            this.untyped.typeOf({ title: "no class" }),
            this.untyped.typeOf("text")
        ];
    }
}
''', [:])
        context.registerSingleton(Untyped, new Untyped())

        when:
        List<String> types = context.getBean(context.classLoader.loadClass("app.Desk")).types()

        then: "an object of a data class, of a class that extends one, and of an error class arrive as the Java types of their classes"
        types[0] == "app.Book"
        types[1] == "app.Novel"
        types[2] == "app.Lost"

        and: "an object of a class that is no data arrives as the engine hands it over, and one of no class as a copy"
        types[3].contains("Polyglot")
        types[4] == "java.util.LinkedHashMap"
        types[5] == "java.lang.String"

        cleanup:
        context?.close()
    }
}
