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
        shelf.contains("public double count()")
        shelf.contains("public boolean has(String title)")
        shelf.contains("public CompletionStage<Book> later(String title)")
        shelf.contains("public void clear()")

        and: "a field holds what it starts as"
        book.contains("protected List<String> tags;")
        book.contains("protected double copies;")
        book.contains("protected boolean sold;")
        book.contains("protected String note;")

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
        desk.contains("public CompletionStage<Book> later(String title, double copies)")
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
