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

import java.util.concurrent.TimeUnit

/**
 * What the build makes of what TypeScript leaves unsaid: a method or a field without a type, and a property that is
 * written as an accessor.
 */
class InferenceSpec extends AbstractTypeScriptTypeElementSpec {

    void "a union of values of one type is that type, and an alias stands for the type it names"() {
        when:
        Map<String, String> sources = buildStubSources(["app/modes.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Book, Id, Maybe, Titles } from "./types";

type Mode = "fast" | "slow";
type Step = 1 | 2 | 3;

@Singleton
export class Modes {
    run(mode: Mode, step: Step, loud: true | false): "done" | "failed" | null {
        return mode === "fast" && step === 1 && loud ? "done" : null;
    }

    find(id: Id): Maybe<Book> {
        return null;
    }

    titles(written: "short" | "long"): Titles {
        return [];
    }

    mixed(value: string | number): Mode | Step {
        return "fast";
    }
}
'''], ["app/types.ts": '''\
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }
}

export type Id = string;
export type Maybe<T> = T | null;
export type Titles = Maybe<string>[];
'''])

        then: "string literals written in place are a string, numbers a number, and the two of a boolean a boolean"
        sources["app.Modes"].contains("public String run(Mode mode, double step, boolean loud)")

        and: "an alias of string literals is an enum of its own"
        sources["app.Mode"].contains("public enum Mode implements JsEnum")

        and: "an alias is the type it names, with its type arguments, also where another file declares it"
        sources["app.Modes"].contains("public Book find(String id)")
        sources["app.Modes"].contains("public List<String> titles(String written)")

        and: "a union of types that differ to Java is an object"
        sources["app.Modes"].contains("public Object mixed(Object value)")
    }

    private static final String SOURCE = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Book {
    tags = ["new"];
    copies = 1;
    sold = false;
    note = "none";

    constructor(readonly title: string, readonly pages: int) {
    }

    get label(): string {
        return `${this.title} (${this.pages})`;
    }

    get shortTitle() {
        return this.title.substring(0, 3);
    }

    set firstTag(tag: string) {
        this.tags[0] = tag;
    }
}

@Singleton
export class Shelf {
    private readonly books = [new Book("Dune", 412), new Book("Emma", 474)];
    private prefix = "Shelf";

    get size(): int {
        return this.books.length;
    }

    get name() {
        return `${this.prefix} of ${this.books.length}`;
    }

    set name(value: string) {
        this.prefix = value;
    }

    first() {
        return this.books[0];
    }

    titles() {
        return this.books.map(book => book.title);
    }

    count() {
        return this.books.length;
    }

    has(title: string) {
        return this.books.some(book => book.title === title);
    }

    async later(title: string) {
        await Promise.resolve();
        return this.books.find(book => book.title === title) ?? null;
    }

    clear() {
        this.books.length = 0;
    }
}
'''

    void "a type that is left to the compiler is the type it infers"() {
        when:
        Map<String, String> sources = buildStubSources("app", SOURCE)
        String shelf = sources["app.Shelf"]
        String book = sources["app.Book"]

        then: "a method returns what the compiler worked out, an async one a stage of it, and one that returns nothing is void"
        shelf.contains("public Book first()")
        shelf.contains("public List<String> titles()")
        shelf.contains("public int count()")
        shelf.contains("public boolean has(String title)")
        shelf.contains("public CompletionStage<Book> later(String title)")
        shelf.contains("public void clear()")

        and: "a field holds what it starts as"
        book.contains("protected List<String> tags;")
        book.contains("protected double copies = 1.0d;")
        book.contains("protected boolean sold = false;")
        book.contains("protected String note = \"none\";")

        when:
        ApplicationContext context = buildContext(SOURCE)
        def bean = getBean(context, "app.Shelf")
        def first = bean.first()

        then: "and Java is handed what the types say"
        first.class.name == "app.Book"
        first.title == "Dune"
        first.tags == ["new"]
        bean.titles() == ["Dune", "Emma"]
        bean.count() == 2.0d
        bean.has("Emma")
        !bean.has("Ulysses")
        bean.later("Emma").toCompletableFuture().get(5, TimeUnit.SECONDS).pages == 474
        bean.later("Ulysses").toCompletableFuture().get(5, TimeUnit.SECONDS) == null

        cleanup:
        context?.close()
    }

    void "an inferred type that the source has no name for is the type all the same"() {
        given: "a class whose methods return what another module declares, which it does not import"
        Map<String, String> sources = [
            "app/books.ts": '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Serdeable
export class Book {
    constructor(readonly title: string, readonly pages: int) {
    }
}

export enum Genre {
    Novel = "novel",
    Essay = "essay"
}

@Singleton
export class Library {
    private readonly books = [new Book("Dune", 412), new Book("Emma", 474)];

    first() {
        return this.books[0];
    }

    byTitle() {
        return new Map(this.books.map(book => [book.title, book]));
    }

    genre(title: string) {
        return title === "Dune" ? Genre.Novel : Genre.Essay;
    }

    pages(): int {
        return this.books.length;
    }
}
''',
            "app/desk.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Library } from "./books";

class Slip {
    constructor(readonly title: string) {
    }
}

@Singleton
export class Desk {
    private readonly open = Desk.most() > 0;
    static readonly limit = Desk.most();

    constructor(private readonly library: Library, readonly greeting = ["Good", "day"].join(" ")) {
    }

    static most() {
        return 3 * 2;
    }

    lend() {
        return this.library.first();
    }

    index() {
        return this.library.byTitle();
    }

    genre(title: string) {
        return this.library.genre(title);
    }

    later(title: string, copies = this.library.pages()) {
        return Promise.resolve(copies > 0 ? this.library.first() : null);
    }

    get busiest() {
        return this.library.first();
    }

    set busiest(book) {
        this.library.first();
    }

    private helper() {
        return this.library.byTitle();
    }

    slip() {
        return new Slip(this.library.first().title);
    }

    isOpen() {
        return this.open;
    }
}
''']

        when:
        String desk = buildStubSources(sources, [:])["app.Desk"]

        then: "a type of another module is the type, in a map, in a promise and as it is"
        desk.contains("public Book lend()")
        desk.contains("public Map<String, Book> index()")
        desk.contains("public Genre genre(String title)")
        desk.contains("public CompletionStage<Book> later(String title, Integer copies)")
        desk.contains("public Book getBusiest()")
        desk.contains("public void setBusiest(Book book)")

        and: "so is one the module declares and does not export, a static method, and what is private"
        desk.contains("public Slip slip()")
        desk.contains("public static double most()")
        desk.contains("public boolean isOpen()")
    }

    void "an inferred type that is long is written in full"() {
        given:
        String names = ("a".."z").collect { "p" + it }.join(", ")
        String source = """\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Wide {
    all() {
        ${("a".."z").collect { "const p$it = \"$it\";" }.join(" ")}
        return { $names };
    }
}
"""

        when:
        Map<String, String> sources = buildStubSources("app", source)
        String shape = sources.find { name, text -> text.contains("getPz()") }?.value

        then: "an object of twenty-six properties is a shape with all of them, where the checker prints the first few"
        shape != null
        ("a".."z").every { shape.contains("public String getP$it()") }
        sources["app.Wide"].contains(" all()")
        !sources["app.Wide"].contains("Object all()")
    }

    void "a field a data class keeps to itself has the type the compiler infers"() {
        given: "private fields that start as what another module returns, and as an object too long to print in a line"
        String wide = ("a".."z").collect { "p$it: \"$it\" as string" }.join(", ")
        Map<String, String> sources = [
            "app/books.ts": '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Book {
    constructor(readonly title: string, readonly pages: int) {
    }
}

export function first(): Book {
    return new Book("Dune", 412);
}

export function byTitle(): Map<string, Book> {
    return new Map([["Dune", first()]]);
}
''',
            "app/loan.ts": """\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { first, byTitle } from "./books";

@Serdeable
export class Loan {
    private current = first();
    private index = byTitle();
    private wide = { $wide };

    constructor(readonly reader: string) {
    }
}
""".toString()]

        when:
        Map<String, String> stubs = buildStubSources(sources, [:])
        String loan = stubs["app.Loan"]
        String shape = stubs.find { name, text -> text.contains("getPz()") }?.value

        then: "a type the module does not import is the type, where it was an Object"
        loan.contains("protected Book current;")
        loan.contains("protected Map<String, Book> index;")

        and: "a long one is a shape with every property, where it was an Object as well"
        shape != null
        ("a".."z").every { shape.contains("public String getP$it()") }
        loan.contains("protected LoanWide wide;")
    }

    void "a number that comes from an int is an int"() {
        given:
        Map<String, String> sources = [
            "app/books.ts": '''\
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";

export interface Book {
    title: string;
    pages: int;
}

@Singleton
export class Library {
    pages(): int {
        return 412;
    }

    sold(): long {
        return 5_000_000_000;
    }

    async counted(): Promise<int> {
        return 412;
    }
}

export function held(): int {
    return 7;
}
''',
            "app/counter.ts": '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int, long, JavaList } from "micronaut";
import { Library, held } from "./books";
import type { Book } from "./books";

@Serdeable
export class Stock {
    held = held();
    private spare = held();
    half = held() / 2;

    constructor(readonly name: string) {
    }
}

@Singleton
export class Counter {
    readonly weight: long = 3;

    constructor(private readonly library: Library) {
    }

    size(): int {
        return 2;
    }

    total() {
        return this.size();
    }

    most(limit = this.size()) {
        return limit;
    }

    get count() {
        return (this.total());
    }

    pages() {
        return this.library.pages();
    }

    sold() {
        return this.library.sold();
    }

    weighed() {
        return this.weight;
    }

    of(book: Book) {
        return book.pages;
    }

    entries(list: JavaList<string>) {
        return list.size();
    }

    last(list: JavaList<string>) {
        return list.length;
    }

    half() {
        return this.size() / 2;
    }

    either(flag: boolean) {
        if (flag) {
            return this.size();
        }
        return this.library.sold();
    }

    orHalf(flag: boolean) {
        if (flag) {
            return this.size();
        }
        return 0.5;
    }

    twice() {
        const count = [1, 2].map(() => { return 0.5; });
        return this.size();
    }

    viaConstant() {
        const size = this.size();
        const same = size;
        return same;
    }

    viaVariable() {
        let size = this.size();
        size = size / 2;
        return size;
    }

    larger(flag: boolean) {
        return flag ? this.size() : (this.total());
    }

    async later() {
        return this.library.sold();
    }

    async awaited() {
        const sold = await this.later();
        return sold;
    }

    async counted() {
        return await this.library.counted();
    }

    async halved() {
        return this.size() / 2;
    }
}
''']

        when:
        Map<String, String> stubs = buildStubSources(sources, [:])
        String counter = stubs["app.Counter"]
        String stock = stubs["app.Stock"]

        then: "what a method declared as an int returns is an int: in a field, a parameter and what a method returns"
        stock.contains("protected int held;")
        stock.contains("protected Integer spare;")
        stock.contains("protected double half;")
        counter.contains("public int total()")
        counter.contains("public int most(Integer limit)")

        and: "also where it comes by way of one that leaves its type out, and from another module"
        counter.contains("public int getCount()")
        counter.contains("public int pages()")
        counter.contains("public long sold()")

        and: "so is what a field, a property of a shape and a Java object are declared as"
        counter.contains("public long weighed()")
        counter.contains("public int of(Book book)")
        counter.contains("public int entries(List<String> list)")
        counter.contains("public int last(List<String> list)")

        and: "a number that is worked out, or that is not the same number every time, is a number"
        counter.contains("public double half()")
        counter.contains("public double either(boolean flag)")
        counter.contains("public double orHalf(boolean flag)")

        and: "what a function within the method returns is not what the method returns"
        counter.contains("public int twice()")

        and: "a constant is what it starts as, a variable is not, and a condition is either of its two values"
        counter.contains("public int viaConstant()")
        counter.contains("public double viaVariable()")
        counter.contains("public int larger(boolean flag)")

        and: "an async method returns a promise of the number, also of one it awaited"
        counter.contains("public CompletionStage<Long> later()")
        counter.contains("public CompletionStage<Long> awaited()")
        counter.contains("public CompletionStage<Integer> counted()")
        counter.contains("public CompletionStage<Double> halved()")
    }

    void "the length of an array or a string and the size of a map are an int (BL94)"() {
        when:
        Map<String, String> sources = buildStubSources("app", '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Lengths {
    private readonly books = ["Dune", "Emma"];
    private readonly byTitle = new Map<string, number>();
    private readonly seen = new Set<string>();
    private readonly bytes = new Uint8Array(3);

    array() {
        return this.books.length;
    }

    text(title: string) {
        const length = title.length;
        return length;
    }

    map() {
        return this.byTitle.size;
    }

    either(all: boolean) {
        return all ? this.seen.size : this.bytes.length;
    }

    async later() {
        await Promise.resolve();
        return this.books.length;
    }

    half() {
        return this.books.length / 2;
    }

    ratio(first: boolean) {
        return first ? this.books.length : 0.5;
    }
}
''')

        then:
        sources["app.Lengths"].contains("public int array()")
        sources["app.Lengths"].contains("public int text(String title)")
        sources["app.Lengths"].contains("public int map()")
        sources["app.Lengths"].contains("public int either(boolean all)")
        sources["app.Lengths"].contains("public CompletionStage<Integer> later()")

        and: "but not what is worked out from it"
        sources["app.Lengths"].contains("public double half()")
        sources["app.Lengths"].contains("public double ratio(boolean first)")
    }

    void "a property written as an accessor is a getter and a setter to Java"() {
        when:
        Map<String, String> sources = buildStubSources("app", SOURCE)
        String shelf = sources["app.Shelf"]
        String book = sources["app.Book"]

        then: "named as Java names them, with the type the accessor says or the compiler infers"
        shelf.contains("public int getSize()")
        shelf.contains("public String getName()")
        shelf.contains("public void setName(String value)")
        book.contains("public String getLabel()")
        book.contains("public String getShortTitle()")
        book.contains("public void setFirstTag(String tag)")

        when:
        ApplicationContext context = buildContext(SOURCE)
        def bean = getBean(context, "app.Shelf")
        def loop = eventLoops(context).loops()[0]

        then: "the getter reads the property of the object, and the setter writes it"
        bean.size == 2
        bean.name == "Shelf of 2"
        loop.submit { bean.name = "Rack"; bean.name }.get(5, TimeUnit.SECONDS) == "Rack of 2"

        when: "the class is data"
        def dune = context.classLoader.loadClass("app.Book").newInstance("Dune", 412)
        dune.tags = ["old"]
        dune.firstTag = "classic"

        then: "an accessor runs on an object created from the copy, as a method does, and what it assigned is read back"
        dune.label == "Dune (412)"
        dune.shortTitle == "Dun"
        dune.tags == ["classic"]

        cleanup:
        context?.close()
    }
}
