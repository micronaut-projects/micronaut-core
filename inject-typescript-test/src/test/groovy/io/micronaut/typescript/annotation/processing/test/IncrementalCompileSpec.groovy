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
import io.micronaut.typescript.annotation.processing.test.fixture.CardOf
import io.micronaut.typescript.tool.TypeScriptCompile
import spock.lang.Requires
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * A compilation that keeps its output and compiles the sources that changed: which sources it compiles after an
 * edit, and that its output is then, byte for byte, what a compilation of every source writes, and that every class of
 * it loads.
 */
@Requires({ System.getProperty("micronaut.typescript.tsc") })
class IncrementalCompileSpec extends Specification {

    private static final String ITEMS = '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Item {
    constructor(readonly name: string, readonly price: number) {
    }
}

@Singleton
export class Stock {
    private readonly items = [new Item("shirt", 20), new Item("hat", 5)];

    find(name: string): Item | undefined {
        return this.items.find(item => item.name === name);
    }
}
'''

    private static final String ORDERS = '''\
import { Singleton } from "java:jakarta.inject";
import { Stock } from "./items";

@Singleton
export class Orders {
    constructor(private readonly stock: Stock) {
    }

    price(name: string): number {
        return this.stock.find(name)?.price ?? 0;
    }
}
'''

    private static final String CLOCK = '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Clock {
    now(): string {
        return "noon";
    }
}
'''

    // what a source returns of another without importing it: the compiler works the type out
    private static final String FACTORY = '''\
import { Item } from "../shop/items";

export function cheapest() {
    return new Item("pin", 1);
}
'''

    private static final String OFFERS = '''\
import { Singleton } from "java:jakarta.inject";
import { cheapest } from "./factory";

@Singleton
export class Offers {
    first() {
        return cheapest();
    }
}
'''

    // what a source reads of another through a module that exports it again
    private static final String TILL = '''\
import { Singleton } from "java:jakarta.inject";
import { Money, Id } from "./index";

@Singleton
export class Till {
    total(): number {
        const money: Money = { amount: 5 };
        return money.amount;
    }

    name(): Id {
        return "till";
    }
}
'''

    private static final String RATING = '''\
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";

@Serdeable
export class Points {
    constructor(@JsonProperty("points") readonly value: number) {
    }
}

@Serdeable
export class Rating {
    constructor(readonly score: number) {
    }
}
'''

    private static final String LISTED = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Rating } from "./rating";

@Serdeable
export class Item {
    constructor(readonly rating: Rating) {
    }
}
'''

    @TempDir
    Path directory

    // the compiler process and the declarations of the Java API, which every compilation of the specification shares
    @Shared
    TypeScriptCompile.Session session = new TypeScriptCompile.Session()

    private Path source
    private Path output
    private Path nodeModules
    private Path testsIn
    private String messages = ""
    private TypeScriptCompile last

    def setup() {
        source = directory.resolve("src")
        output = directory.resolve("classes")
        write("shop/items.ts", ITEMS)
        write("shop/orders.ts", ORDERS)
        write("clock/clock.ts", CLOCK)
        write("offers/factory.ts", FACTORY)
        write("offers/offers.ts", OFFERS)
    }

    def cleanupSpec() {
        session.close()
    }

    void "the first compilation compiles every source, and one after no edit compiles none"() {
        expect:
        compile() == ["clock/clock.ts", "offers/factory.ts", "offers/offers.ts", "shop/items.ts", "shop/orders.ts"]
        last.outputChanges == null
        sameAsACompilationOfEverySource()

        and: "nothing to do"
        compile() == []
        last.outputChanges.written().empty
        last.outputChanges.removed().empty
    }

    void "an edit of what a method does compiles its source, and writes its module and no class"() {
        given:
        compile()

        when:
        write("shop/items.ts", ITEMS.replace('return this.items.find(item => item.name === name);', '''\
// the first of that name
        const found = this.items.find(item => item.name === name);
        return found;'''))

        then: "the source that imports it is not compiled: what it sees of the other is what it was"
        compile() == ["shop/items.ts"]
        last.outputChanges.written().findAll { it.endsWith(".class") }.empty
        last.outputChanges.written().contains("META-INF/micronaut/typescript/modules/shop/items.js")
        last.outputChanges.removed().empty
        sameAsACompilationOfEverySource()

        and: "the application runs with the edit"
        price("shirt") == 20d
    }

    void "an edit of what a class declares compiles the sources that import its source"() {
        given:
        compile()

        when: "a method of the bean takes another parameter"
        write("shop/items.ts", ITEMS.replace('find(name: string): Item | undefined {', 'find(name: string, fallback?: Item): Item | undefined {'))

        then: "the source that imports it, the one that imports a type of it, the one that imports what the second declares with that type, and no other"
        compile() == ["offers/factory.ts", "offers/offers.ts", "shop/items.ts", "shop/orders.ts"]
        sameAsACompilationOfEverySource()
    }

    void "a source whose Java type names a type it does not import is compiled when that type changes"() {
        given:
        compile()

        when: "the data class has another property, which the method of a third source returns without naming it"
        write("shop/items.ts", ITEMS.replace('constructor(readonly name: string, readonly price: number) {', 'constructor(readonly name: string, readonly price: number, readonly size: number = 1) {'))

        then: "the importers, and the source that returns the type through another"
        compile() == ["offers/factory.ts", "offers/offers.ts", "shop/items.ts", "shop/orders.ts"]
        sameAsACompilationOfEverySource()
    }

    void "an edit reaches the sources that import what changed through a module that exports it again"() {
        given: "a module that exports what another declares, and a source that imports from it alone"
        write("prices/money.ts", '''\
export interface Money {
    amount: number;
}

export type Id = string;
''')
        write("prices/index.ts", 'export * from "./money";\n')
        write("prices/till.ts", TILL)
        compile()

        when: "a property is of another type, which only what a method of the third source does reads"
        write("prices/money.ts", '''\
export interface Money {
    amount: string;
}

export type Id = string;
''')

        then: "the third source is compiled, and says so"
        !run()
        messages.contains("till.ts")

        when: "the alias its signatures are written with is another type"
        write("prices/money.ts", '''\
export interface Money {
    amount: number;
}

export type Id = number;
''')
        write("prices/till.ts", TILL.replace('return "till";', 'return 1;'))

        then: "its Java type is written with the other type"
        compile() == ["prices/index.ts", "prices/money.ts", "prices/till.ts"]
        sameAsACompilationOfEverySource()
    }

    void "an edit of an alias reaches a source that imports it through a module that exports it again"() {
        given:
        write("prices/money.ts", 'export type Id = string;\n')
        write("prices/index.ts", 'export * from "./money";\n')
        write("prices/tags.ts", '''\
import { Singleton } from "java:jakarta.inject";
import { Id } from "./index";

@Singleton
export class Tags {
    same(id: Id): Id {
        return id;
    }
}
''')
        compile()

        when: "the alias is another type, and the source that is written with it compiles as it is"
        write("prices/money.ts", 'export type Id = number;\n')

        then: "its Java type is written with the other type"
        compile() == ["prices/index.ts", "prices/money.ts", "prices/tags.ts"]
        sameAsACompilationOfEverySource()
    }

    void "an edit reaches the sources that import a type through what another source returns"() {
        given: "a source that returns a type of another, and one that imports the first alone"
        write("prices/money.ts", '''\
export interface Money {
    amount: number;
}
''')
        write("prices/mint.ts", '''\
import { Money } from "./money";

export function coin(): Money {
    return { amount: 1 } as unknown as Money;
}
''')
        write("prices/purse.ts", '''\
import { Singleton } from "java:jakarta.inject";
import { coin } from "./mint";

@Singleton
export class Purse {
    total(): number {
        return coin().amount + 1;
    }
}
''')
        compile()

        when: "the property is a string: the declarations of the source between are what they were"
        write("prices/money.ts", '''\
export interface Money {
    amount: string;
}
''')

        then: "the third source returns a string where it says a number"
        !run()
        messages.contains("purse.ts")
    }

    void "an edit that does not compile leaves the output, and the next one starts from what it was"() {
        given:
        compile()

        when: "the bean loses the method another source calls"
        write("shop/items.ts", ITEMS.replace('find(name: string)', 'lookup(name: string)'))

        then: "the source that calls it is compiled with it, and says so"
        !run()
        messages.contains("orders.ts")
        messages.contains("'find'")
        price("hat") == 5d

        when: "the other source follows"
        write("shop/orders.ts", ORDERS.replace('this.stock.find(name)', 'this.stock.lookup(name)'))

        then:
        compile() == ["offers/factory.ts", "offers/offers.ts", "shop/items.ts", "shop/orders.ts"]
        sameAsACompilationOfEverySource()
        price("hat") == 5d
    }

    void "the serializer of a list is written again when an object that its elements hold through another is of another shape"() {
        given:
        write("lists/rating.ts", RATING)
        write("lists/item.ts", LISTED)
        write("lists/order.ts", LISTED.replace("Item", "Order").replace("Rating", "Item").replace("rating", "item"))
        compile()

        expect:
        Files.exists(output.resolve("lists/OrderSerdeListSerializer.class"))

        when: "the object has another property"
        write("lists/rating.ts", RATING.replace("readonly score: number", "readonly score: number, readonly by: string"))

        then:
        compile() == ["lists/item.ts", "lists/order.ts", "lists/rating.ts"]
        last.outputChanges.written().containsAll(["lists/OrderSerdeListSerializer.class", "lists/ItemSerdeListSerializer.class"])
        sameAsACompilationOfEverySource()

        when: "an annotation says how it is serialized, which its declarations do not say"
        write("lists/rating.ts", RATING.replace("readonly score", '@JsonProperty("points") readonly score'))

        then: "no list that holds one is written by a serializer that knows nothing of it"
        compile() == ["lists/item.ts", "lists/order.ts", "lists/rating.ts"]
        !Files.exists(output.resolve("lists/OrderSerdeListSerializer.class"))
        !Files.exists(output.resolve("lists/ItemSerdeListSerializer.class"))
        sameAsACompilationOfEverySource()
    }

    void "a new source is compiled alone, and a deleted one takes what was written for it"() {
        given:
        compile()

        when:
        write("shop/shelf.ts", '''\
import { Singleton } from "java:jakarta.inject";
import { Item } from "./items";

@Singleton
export class Shelf {
    private readonly items: Item[] = [];

    add(item: Item): number {
        this.items.push(item);
        return this.items.length;
    }
}
''')

        then:
        compile() == ["shop/shelf.ts"]
        Files.exists(output.resolve('shop/$Shelf$Definition.class'))
        sameAsACompilationOfEverySource()

        when: "the class is given another name"
        write("shop/shelf.ts", Files.readString(source.resolve("shop/shelf.ts")).replace("export class Shelf {", "export class Rack {"))

        then: "what was written for the old name is gone"
        compile() == ["shop/shelf.ts"]
        !Files.exists(output.resolve("shop/Shelf.class"))
        !Files.exists(output.resolve('shop/$Shelf$Definition.class'))
        Files.exists(output.resolve('shop/$Rack$Definition.class'))
        last.outputChanges.removed().contains("shop/Shelf.class")
        sameAsACompilationOfEverySource()

        when:
        Files.delete(source.resolve("shop/shelf.ts"))

        then: "nothing is left to compile, and nothing of the source is left"
        compile() == []
        !Files.exists(output.resolve("shop/Rack.class"))
        !Files.exists(output.resolve("META-INF/micronaut/typescript/modules/shop/shelf.js"))
        !Files.exists(output.resolve(TypeScriptCompile.DECLARATIONS + "shop/shelf.d.ts"))
        sameAsACompilationOfEverySource()
    }

    @Requires({ System.getProperty("micronaut.typescript.node-modules") })
    void "a test file among sources whose tests are elsewhere is left out, and what was written for it goes"() {
        given: "a test file that was compiled with the sources"
        nodeModules = Path.of(System.getProperty("micronaut.typescript.node-modules"))
        write("shop/items.test.ts", '''\
import { expect, test } from "vitest";
import { Item } from "./items";

test("an item has a price", () => {
    expect(new Item("shirt", 20).price).toBe(20);
});
''')
        compile()
        Path module = output.resolve("META-INF/micronaut/typescript/modules/shop/items.test.js")

        expect:
        Files.exists(module)

        when: "the tests of the sources are said to be in a directory of their own"
        testsIn = directory.resolve("test")

        then: "no other source is compiled, and nothing of the test file is left"
        compile() == []
        messages.contains("warning: 1 test file(s) among the sources are not compiled, since the tests of these sources are in ${testsIn}: [${source.resolve("shop/items.test.ts")}]")
        !Files.exists(module)
        files(output).keySet().findAll { it.contains("items.test") || it.contains("items_test") }.empty
        last.outputChanges.removed().contains("META-INF/micronaut/typescript/modules/shop/items.test.js")
        sameAsACompilationOfEverySource()

        and: "said once to what compiles on every edit"
        compile() == []
        messages == ""

        when: "an edit of the test file"
        write("shop/items.test.ts", Files.readString(source.resolve("shop/items.test.ts")).replace("an item has a price", "an item costs"))

        then:
        compile() == []
        !Files.exists(module)

        when: "the file is a source like the others again"
        testsIn = null

        then:
        compile() == ["shop/items.test.ts"]
        Files.exists(module)
    }

    void "the source of a class is compiled when a class that extends it comes, goes or extends it no longer: #kind"() {
        given: "a class, one that extends it and one that extends that, each in a source of its own"
        write("shapes/shape.ts", shape)
        write("shapes/circle.ts", circle)
        write("shapes/ring.ts", ring)
        compile()

        when: "what a method of the class that extends the other does"
        write("shapes/circle.ts", circle.replace('return "round";', 'return "very round";'))

        then: "its source alone"
        compile() == ["shapes/circle.ts"]
        sameAsACompilationOfEverySource()

        when: "another class extends the last"
        write("shapes/disc.ts", ring.replace("Ring", "Disc"))

        then: "with the sources of all it extends, whose Java types name it, and no other"
        compile() == ["shapes/circle.ts", "shapes/disc.ts", "shapes/shape.ts"]
        sameAsACompilationOfEverySource()

        when: "it is gone"
        Files.delete(source.resolve("shapes/disc.ts"))

        then:
        compile() == ["shapes/circle.ts", "shapes/shape.ts"]
        !Files.exists(output.resolve("shapes/Disc.class"))
        sameAsACompilationOfEverySource()

        when: "a class extends no other any more"
        write("shapes/ring.ts", alone)

        then:
        compile() == ["shapes/circle.ts", "shapes/ring.ts", "shapes/shape.ts"]
        sameAsACompilationOfEverySource()

        when: "and extends the first of them, past the one it extended"
        write("shapes/ring.ts", ring.replace("Circle", "Shape").replace("./circle", "./shape"))

        then:
        compile() == ["shapes/ring.ts", "shapes/shape.ts"]
        sameAsACompilationOfEverySource()

        where:
        kind | shape | circle | ring | alone
        "an object of a class" | shapes("", "Shape", "") | shapes("", "Circle", "Shape") | shapes("", "Ring", "Circle") | shapes("", "Ring", "")
        "data" | shapes("Introspected", "Shape", "") | shapes("Introspected", "Circle", "Shape") | shapes("Introspected", "Ring", "Circle") | shapes("Introspected", "Ring", "")
        "a bean" | shapes("Singleton", "Shape", "") | shapes("Singleton", "Circle", "Shape") | shapes("Singleton", "Ring", "Circle") | shapes("Singleton", "Ring", "")
        "an error" | shapes("", "Shape", "Error") | shapes("", "Circle", "Shape") | shapes("", "Ring", "Circle") | shapes("", "Ring", "Error")
    }

    private static String shapes(String annotation, String name, String extended) {
        String text = ""
        if (annotation) {
            text += "import { $annotation } from \"java:${annotation == "Singleton" ? "jakarta.inject" : "io.micronaut.core.annotation"}\";\n"
        }
        if (extended && extended != "Error") {
            text += "import { $extended } from \"./${extended.toLowerCase()}\";\n"
        }
        text += "\n" + (annotation ? "@$annotation\n" : "") + "export class $name${extended ? " extends $extended" : ""} {\n"
        return text + "    look(): string {\n        return \"round\";\n    }\n}\n"
    }

    void "a class that is compiled again because of what it imports is written as it is with the class it extends"() {
        given: "a class whose source imports another beside the one it extends"
        write("shapes/shape.ts", 'export class Shape {\n    corners = 0;\n}\n')
        write("shapes/ink.ts", 'export type Ink = string;\n')
        write("shapes/circle.ts", '''\
import { Ink } from "./ink";
import { Shape } from "./shape";

export class Circle extends Shape {
    private ink?: Ink;

    fill(): boolean {
        return this.ink !== undefined;
    }
}
''')
        compile()

        when: "the other declares something else, and the class what it did"
        write("shapes/ink.ts", 'export type Ink = string;\nexport type Paint = string;\n')

        then:
        compile() == ["shapes/circle.ts", "shapes/ink.ts"]
        sameAsACompilationOfEverySource()
    }

    void "a source that is deleted while another imports it does not compile"() {
        given:
        compile()

        when:
        Files.delete(source.resolve("offers/factory.ts"))

        then:
        !run()
        messages.contains("offers.ts")
    }

    void "what a source declares to every other compiles them all"() {
        given:
        write("shop/ambient.d.ts", "declare const RELEASE: string;\n")
        compile()

        when:
        write("shop/ambient.d.ts", "declare const RELEASE: string;\ndeclare const BUILD: number;\n")

        then:
        compile().size() == 6
        last.outputChanges == null
        sameAsACompilationOfEverySource()
    }

    void "what a visitor writes from every class is written from the classes of every source"() {
        given: "two classes the configuration is bound to, whose properties one file of the output lists"
        write("settings/engine.ts", '''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("engine")
export class EngineSettings {
    cylinders: number = 4;
}
''')
        write("settings/wheels.ts", '''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";

@ConfigurationProperties("wheels")
export class WheelSettings {
    count: number = 4;
}
''')
        compile()
        String listed = "META-INF/spring-configuration-metadata.json"

        expect:
        Files.readString(output.resolve(listed)).contains("engine.cylinders")
        Files.readString(output.resolve(listed)).contains("wheels.count")

        when: "one of them has another property"
        write("settings/engine.ts", Files.readString(source.resolve("settings/engine.ts")).replace("cylinders: number = 4;", "cylinders: number = 4;\n    turbo: boolean = false;"))

        then: "its source alone is compiled, and the file lists the properties of both: the visitor saw the class of the other"
        compile() == ["settings/engine.ts"]
        last.outputChanges.written().contains(listed)
        Files.readString(output.resolve(listed)).contains("engine.turbo")
        Files.readString(output.resolve(listed)).contains("wheels.count")
        sameAsACompilationOfEverySource()

        when: "what a method of another source does changes"
        write("clock/clock.ts", CLOCK.replace('return "noon";', 'return "midnight";'))

        then: "its source alone, and the file is what it was"
        compile() == ["clock/clock.ts"]
        sameAsACompilationOfEverySource()
    }

    void "an edit of what a Java method does is no other class path, and an edit of what a Java class declares is"() {
        given: "a Java class of the project, compiled into a directory of the class path, which a source calls"
        Path java = directory.resolve("java")
        String salutation = '''\
package base;

public final class Salutation {
    public static String text() {
        return "Hello";
    }
}
'''
        compileJava(java, salutation)
        write("clock/clock.ts", '''\
import { Singleton } from "java:jakarta.inject";
import { Salutation } from "java:base";

@Singleton
export class Clock {
    now(): string {
        return Salutation.text() + ", it is noon";
    }
}
''')
        List<Path> against = [java.resolve("classes")]
        compile([], against)

        when: "the Java method returns something else, and a method of a TypeScript source does"
        compileJava(java, salutation.replace('return "Hello";', 'String greeting = "Good day";\n        return greeting;'))

        then: "nothing is compiled for the Java edit alone"
        compile([], against) == []

        when:
        write("shop/orders.ts", ORDERS.replace('?? 0', '?? -1'))

        then: "and the edited source alone after it"
        compile([], against) == ["shop/orders.ts"]
        sameAsACompilationOfEverySource([], against)

        when: "the Java class declares another method"
        compileJava(java, salutation.replace('    public static String text() {', '    public static String words() {\n        return "Hi";\n    }\n\n    public static String text() {'))

        then: "every source is compiled against it"
        compile([], against).size() == 5
        sameAsACompilationOfEverySource([], against)
    }

    private static void compileJava(Path project, String source) {
        Path file = project.resolve("src/base/Salutation.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        Files.createDirectories(project.resolve("classes"))
        assert javax.tools.ToolProvider.systemJavaCompiler.run(null, null, null, "-proc:none", "-d", project.resolve("classes").toString(), file.toString()) == 0
    }

    void "what a visitor writes beside a class, named after no source, goes when the class no longer asks for it"() {
        given: "a class a visitor registers a bean beside: the bean definition is named after the bean, a Java class"
        String racks = '''\
import { Shelved } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Shelved
export class Rack {
    size(): number {
        return 1;
    }
}
'''
        write("shop/racks.ts", racks)
        compile()
        Set<String> beside = files(output).keySet().findAll { it.contains("Shelf") }

        expect:
        !beside.empty

        when: "the class is no longer marked"
        write("shop/racks.ts", racks.replace("@Shelved\n", ""))

        then: "its source alone is compiled, and what the visitor wrote for it is gone"
        compile() == ["shop/racks.ts"]
        files(output).keySet().findAll { it.contains("Shelf") }.empty
        sameAsACompilationOfEverySource()

        when: "and marked again"
        write("shop/racks.ts", racks)

        then:
        compile() == ["shop/racks.ts"]
        files(output).keySet().findAll { it.contains("Shelf") } == beside
        sameAsACompilationOfEverySource()
    }

    void "the Java source a visitor writes for a class belongs to the source of the class"() {
        given: "two classes for each of which a visitor writes a bean, named otherwise than the class, and one beside them"
        write("cards/books.ts", carded("Book", "@Carded"))
        write("cards/authors.ts", carded("Author", "@Carded"))
        write("cards/plain.ts", carded("Plain", ""))
        compile()

        expect:
        cards() == ["CardOfAuthor": "Author name", "CardOfBook": "Book name"]

        when: "one of the classes has another property"
        write("cards/books.ts", carded("Book", "@Carded").replace("name: string", "name: string, readonly pages: number"))

        then: "its source alone is compiled, and what the visitor writes for it is written again"
        compile() == ["cards/books.ts"]
        last.outputChanges != null
        cards() == ["CardOfAuthor": "Author name", "CardOfBook": "Book name pages"]
        sameAsACompilationOfEverySource()

        when: "the class is no longer marked"
        write("cards/books.ts", carded("Book", ""))

        then: "the bean is gone, with its definition and the entry that names it"
        compile() == ["cards/books.ts"]
        last.outputChanges.removed().containsAll(["cards/CardOfBook.class", 'cards/$CardOfBook$Definition.class',
            'META-INF/micronaut/io.micronaut.inject.BeanDefinitionReference/cards.$CardOfBook$Definition'])
        cards() == ["CardOfAuthor": "Author name"]
        sameAsACompilationOfEverySource()

        when: "and the source of the other is deleted"
        Files.delete(source.resolve("cards/authors.ts"))

        then:
        compile() == []
        last.outputChanges != null
        cards() == [:]
        sameAsACompilationOfEverySource()
    }

    void "the Java source a visitor writes for several classes is written again from all of them: #said"() {
        given: "a class the visitor writes for the classes of two sources"
        write("cards/books.ts", carded("Book", mark))
        write("cards/authors.ts", carded("Author", mark))
        write("cards/plain.ts", carded("Plain", ""))
        compile()

        expect:
        cards()["Shelf"] == "Author Book"

        when: "one of the classes has another property"
        write("cards/books.ts", carded("Book", mark).replace("name: string", "name: string, readonly pages: number"))

        then:
        compile() == ["cards/books.ts"]
        last.outputChanges != null
        cards() == ["CardOfAuthor": "Author name", "CardOfBook": "Book name pages", "Shelf": "Author Book"]
        sameAsACompilationOfEverySource()

        when: "one of the sources is deleted"
        Files.delete(source.resolve("cards/authors.ts"))
        compile()

        then: "it is written from the other"
        cards() == ["CardOfBook": "Book name pages", "Shelf": "Book"]
        sameAsACompilationOfEverySource()

        when: "and the class of the other is no longer marked"
        write("cards/books.ts", carded("Book", ""))
        compile()

        then:
        cards() == [:]
        sameAsACompilationOfEverySource()

        when: "it is marked again, and then a class of another source is"
        write("cards/books.ts", carded("Book", mark))
        compile()
        write("cards/authors.ts", carded("Author", mark))
        compile()

        then: "the class written for one of them until then is written for both"
        cards() == ["CardOfAuthor": "Author name", "CardOfBook": "Book name", "Shelf": "Author Book"]
        sameAsACompilationOfEverySource()

        where: "the visitor says which classes it writes a class for, and it does not"
        said << [true, false]
        mark = said ? '@Carded({ box: "Shelf" })' : '@Carded({ box: "Shelf", said: false })'
    }

    void "every source is compiled when one of them declares something else and nothing says what a file was written for"() {
        given: "a processor that is none of Micronaut's, which writes a file for each class"
        List<String> options = ["-Afixture.listed.package=cards"]
        write("cards/books.ts", carded("Book", ""))
        write("cards/authors.ts", carded("Author", ""))
        compile(options)

        expect:
        Files.exists(output.resolve("cards/listed-Author.txt"))
        Files.exists(output.resolve("cards/listed-Book.txt"))

        when: "what a source declares is what it was"
        write("cards/books.ts", carded("Book", "") + "// a comment\n")

        then: "its source alone is compiled"
        compile(options) == ["cards/books.ts"]
        sameAsACompilationOfEverySource(options)

        when: "a source is deleted"
        Files.delete(source.resolve("cards/authors.ts"))
        compile(options)

        then: "the file of its class is gone"
        last.outputChanges == null
        !Files.exists(output.resolve("cards/listed-Author.txt"))
        Files.exists(output.resolve("cards/listed-Book.txt"))
        sameAsACompilationOfEverySource(options)
    }

    private static String carded(String name, String mark) {
        """\
import { Introspected } from "java:io.micronaut.core.annotation";
import { Carded } from "java:io.micronaut.typescript.annotation.processing.test.fixture";

@Introspected
$mark
export class $name {
    constructor(readonly name: string) {
    }
}
"""
    }

    // What the beans say that a visitor wrote for the classes of the output, by the name of the class of each
    private Map<String, String> cards() {
        URLClassLoader loader = new URLClassLoader([output.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = null
        try {
            context = ApplicationContext.builder().classLoader(loader).properties(["micronaut.typescript.event-loops": 1]).start()
            return context.getBeansOfType(CardOf).collectEntries { [it.class.simpleName, it.text()] }.sort()
        } finally {
            context?.close()
            loader.close()
        }
    }

    void "the Java type written for an interface of a library goes when no source names the interface any more"() {
        given: "a library with an interface that has only properties, which has no Java type until a signature names it"
        Path librarySource = directory.resolve("library/src")
        Files.createDirectories(librarySource.resolve("stock"))
        Files.writeString(librarySource.resolve("stock/shapes.ts"), '''\
export interface Basket {
    owner: string;
    total: number;
}

// the mapping of Basket is BasketTargetTypeMapping: a name that starts with the name of this one
export interface BasketTarget {
    aisle: string;
}
''')
        Path library = directory.resolve("library/classes")
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        assert new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [librarySource], classpath(), library, directory.resolve("library/work"),
            TypeScriptCompile.DEFAULT_PACKAGES, []).session(session).run(new PrintStream(told, true)): told.toString()
        List<Path> against = [library]
        String baskets = '''\
import { Singleton } from "java:jakarta.inject";
import { Basket, BasketTarget } from "../stock/shapes";

@Singleton
export class Baskets {
    open(owner: string): Basket {
        return { owner, total: 0 };
    }

    target(aisle: string): BasketTarget {
        return { aisle };
    }
}
'''
        write("shop/baskets.ts", baskets)
        compile([], against)

        expect: "this compilation is the first to name the interfaces, and writes their Java types"
        !Files.exists(library.resolve("stock/Basket.class"))
        Files.exists(output.resolve("stock/Basket.class"))
        Files.exists(output.resolve("stock/BasketTargetTypeMapping.class"))
        Files.exists(output.resolve("stock/BasketTarget.class"))
        Files.exists(output.resolve("stock/BasketTargetTargetTypeMapping.class"))

        when: "one of them is named no longer"
        String one = baskets.replace('import { Basket, BasketTarget }', 'import { Basket }').replace('''
    target(aisle: string): BasketTarget {
        return { aisle };
    }
''', '')
        write("shop/baskets.ts", one)

        then: "its Java type is gone, and the mapping of the other, whose name starts alike, is not"
        compile([], against) == ["shop/baskets.ts"]
        Files.exists(output.resolve("stock/Basket.class"))
        Files.exists(output.resolve("stock/BasketTargetTypeMapping.class"))
        !Files.exists(output.resolve("stock/BasketTarget.class"))
        !Files.exists(output.resolve("stock/BasketTargetTargetTypeMapping.class"))
        sameAsACompilationOfEverySource([], against)

        when: "the other method returns something else too"
        write("shop/baskets.ts", one.replace('import { Basket } from "../stock/shapes";\n', '').replace('open(owner: string): Basket {\n        return { owner, total: 0 };', 'open(owner: string): string {\n        return owner;'))

        then: "the Java type of the interface is gone with what was written for it"
        compile([], against) == ["shop/baskets.ts"]
        files(output).keySet().findAll { it.contains("Basket") && !it.contains("Baskets") && !it.contains("baskets") }.empty
        sameAsACompilationOfEverySource([], against)

        when: "and names it again"
        write("shop/baskets.ts", baskets)

        then:
        compile([], against) == ["shop/baskets.ts"]
        Files.exists(output.resolve("stock/Basket.class"))
        sameAsACompilationOfEverySource([], against)
    }

    void "other declarations of a library that has the same classes compile every source"() {
        given: "a library with an interface that has no Java type, and a source that reads it in what a method does"
        Path librarySource = directory.resolve("library/src")
        Files.createDirectories(librarySource.resolve("stock"))
        String shapes = '''\
export interface Basket {
    owner: string;
    total: number;
}

export function emptyBasket(owner: string): Basket {
    // nothing in it
    return { owner, total: 0 };
}
'''
        Files.writeString(librarySource.resolve("stock/shapes.ts"), shapes)
        Path library = directory.resolve("library/classes")
        Closure<Boolean> compileLibrary = {
            ByteArrayOutputStream told = new ByteArrayOutputStream()
            assert new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [librarySource], classpath(), library, directory.resolve("library/work"),
                TypeScriptCompile.DEFAULT_PACKAGES, []).session(session).incremental(true).run(new PrintStream(told, true)): told.toString()
            true
        }
        compileLibrary()
        List<Path> against = [library]
        write("shop/baskets.ts", '''\
import { Singleton } from "java:jakarta.inject";
import { Basket } from "../stock/shapes";

@Singleton
export class Baskets {
    total(owner: string): number {
        const basket: Basket = { owner, total: 0 };
        return basket.total + 1;
    }
}
''')
        compile([], against)
        Map<String, byte[]> classes = files(library).findAll { it.key.endsWith(".class") }

        when: "what a function of the library does is another line longer"
        Files.writeString(librarySource.resolve("stock/shapes.ts"), shapes.replace('// nothing in it', '// nothing in it\n    // yet'))
        compileLibrary()

        then: "the library declares what it did, and nothing is compiled"
        compile([], against) == []

        when: "a property of the interface is of another type"
        Files.writeString(librarySource.resolve("stock/shapes.ts"), shapes.replace('total: number;', 'total: string;').replace('total: 0', 'total: "0"'))
        compileLibrary()

        then: "the library has the classes it had"
        files(library).findAll { it.key.endsWith(".class") }.every { Arrays.equals(it.value, classes[it.key]) }

        and: "the source that reads the property is compiled, and says so"
        !run([], against)
        messages.contains("baskets.ts")
    }

    void "another installation of the npm packages compiles every source, and an edit leaves what an editor reads alone"() {
        given: "a package the sources import nothing from"
        nodeModules = directory.resolve("node_modules")
        Files.createDirectories(nodeModules.resolve("left-pad"))
        Files.writeString(nodeModules.resolve("left-pad/package.json"), '{ "name": "left-pad", "version": "1.0.0" }\n')
        compile()

        expect:
        compile() == []

        when: "what a method does"
        Path work = directory.resolve("work").toRealPath()
        Closure<List> written = {
            [Files.getLastModifiedTime(work.resolve("tsconfig.editor.json")),
             Files.getLastModifiedTime(work.resolve("node_modules"), java.nio.file.LinkOption.NOFOLLOW_LINKS),
             Files.getLastModifiedTime(work.resolve(".micronaut/types/micronaut-node.d.ts"))]
        }
        List before = written()
        sleep(20)
        write("clock/clock.ts", CLOCK.replace('return "noon";', 'return "midnight";'))

        then: "the configuration of the editor, the link to the packages and the declarations are the files they were"
        compile() == ["clock/clock.ts"]
        written() == before

        when: "the package is another version"
        Files.writeString(nodeModules.resolve("left-pad/package.json"), '{ "name": "left-pad", "version": "1.0.10" }\n')

        then:
        compile().size() == 5
        compile() == []
        sameAsACompilationOfEverySource()
    }

    @Requires({ !System.getProperty("os.name").toLowerCase().contains("win") })
    void "a run that finds nothing to compile starts no compiler and writes the declarations of the Java API no second time"() {
        given: "the compiler behind a script, and no session: a JVM that compiles once, as a command of a build tool does"
        Path tsc = directory.resolve("tsc-of-the-test")
        Files.writeString(tsc, "#!/bin/sh\nexec '${System.getProperty("micronaut.typescript.tsc")}' \"\$@\"\n")
        tsc.toFile().setExecutable(true)
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        Closure<TypeScriptCompile> tool = {
            new TypeScriptCompile(tsc, [source], classpath(), output, directory.resolve("work"), TypeScriptCompile.DEFAULT_PACKAGES, []).incremental(true)
        }
        TypeScriptCompile first = tool()
        assert first.run(new PrintStream(told, true)): told.toString()
        Path declarations = directory.resolve("work").toRealPath().resolve(".micronaut/types/micronaut.d.ts")
        def written = Files.getLastModifiedTime(declarations)

        expect:
        first.compiledSources.size() == 5

        when: "the script starts nothing any more"
        Files.writeString(tsc, "#!/bin/sh\nexit 1\n")
        sleep(20)
        TypeScriptCompile second = tool()

        then: "the run needs no compiler, and the declarations are the file they were"
        second.run(new PrintStream(told, true))
        second.compiledSources == []
        Files.getLastModifiedTime(declarations) == written

        when: "the script is the compiler again, and a source changed"
        Files.writeString(tsc, "#!/bin/sh\nexec '${System.getProperty("micronaut.typescript.tsc")}' \"\$@\"\n")
        write("clock/clock.ts", CLOCK.replace('return "noon";', 'return "one";'))
        TypeScriptCompile third = tool()

        then: "the compiler is started for it, and the declarations are still those that were written"
        third.run(new PrintStream(told, true))
        third.compiledSources == ["clock/clock.ts"]
        Files.getLastModifiedTime(declarations) == written
    }

    void "what the processors warn of is said, with the source and the line"() {
        given: "a bean that keeps a count, of which every event loop has its own"
        write("shop/visits.ts", '''\
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Visits {
    private count = 0;

    seen(): number {
        return ++this.count;
    }
}
''')

        when:
        compile()

        then: "the warning of the processor is among what the tool says"
        messages.readLines().count { it.startsWith("warning: ") && it.contains("shop/visits.ts:4") && it.contains("[count]") && it.contains("every event loop has its own object of the bean") } == 1

        when: "a test file keeps what a hook finds in a variable, as test files do, and a module of the application counts in one"
        nodeModules = Path.of(System.getProperty("micronaut.typescript.node-modules"))
        write("shop/visits.test.ts", '''\
import { beforeAll, expect, test } from "vitest";

let found: number;

beforeAll(() => {
    found = 1;
});

test("what the hook found is there", () => {
    expect(found).toBe(1);
});
''')
        write("shop/hits.ts", '''\
let hits = 0;

export function hit(): number {
    return ++hits;
}
''')
        compile()

        then: "the module is warned of, by its path below the sources and its line, and the test file is not"
        messages.readLines().count { it.startsWith("warning: shop/hits.ts:1: The variable [hits] is assigned by a function") } == 1
        !messages.contains("[found]")

        when: "another source is edited"
        write("clock/clock.ts", CLOCK.replace('return "noon";', 'return "one";'))

        then: "the bean is not compiled again, and is not warned of again"
        compile() == ["clock/clock.ts"]
        !messages.contains("[count]")

        when: "the option that leaves the messages about state out"
        write("shop/visits.ts", Files.readString(source.resolve("shop/visits.ts")) + "\n")

        then:
        compile(["-Amicronaut.typescript.loop.state.messages=false"]).contains("shop/visits.ts")
        !messages.contains("[count]")
    }

    void "another class path, another option or an output that is gone compile every source"() {
        given:
        compile()

        expect: "an option of the processors"
        compile(["-Amicronaut.typescript.loop.state.messages=false"]).size() == 5
        compile(["-Amicronaut.typescript.loop.state.messages=false"]) == []

        when: "the output is removed, as a clean of the build removes it"
        output.toFile().deleteDir()

        then:
        compile(["-Amicronaut.typescript.loop.state.messages=false"]).size() == 5

        when: "the record is one this build does not read"
        Files.writeString(directory.resolve("work/incremental.record"), "something else\n")

        then:
        compile(["-Amicronaut.typescript.loop.state.messages=false"]).size() == 5
        sameAsACompilationOfEverySource(["-Amicronaut.typescript.loop.state.messages=false"])
    }

    private void write(String path, String text) {
        Path file = source.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    // The sources the compilation compiled, which must compile
    private List<String> compile(List<String> options = [], List<Path> against = []) {
        assert run(options, against): messages
        return last.compiledSources.toSorted()
    }

    private boolean run(List<String> options = [], List<Path> against = []) {
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        last = new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [source], against + classpath(), output, directory.resolve("work"),
            TypeScriptCompile.DEFAULT_PACKAGES, options).session(session).incremental(true)
        if (nodeModules != null) {
            last.nodeModules(nodeModules)
        }
        if (testsIn != null) {
            last.testsIn(testsIn)
        }
        boolean compiled = last.run(new PrintStream(told, true))
        messages = told.toString()
        return compiled
    }

    private static List<Path> classpath() {
        System.getProperty("java.class.path").split(File.pathSeparator).collect { Path.of(it) }
    }

    // Compiles every source into another directory, compares the two outputs file by file, and loads every class
    private boolean sameAsACompilationOfEverySource(List<String> options = [], List<Path> against = []) {
        Path all = directory.resolve("all-classes")
        all.toFile().deleteDir()
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        TypeScriptCompile compile = new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [source], against + classpath(), all, directory.resolve("all-work"),
            TypeScriptCompile.DEFAULT_PACKAGES, options).session(session)
        if (nodeModules != null) {
            compile.nodeModules(nodeModules)
        }
        if (testsIn != null) {
            compile.testsIn(testsIn)
        }
        assert compile.run(new PrintStream(told, true)): told.toString()
        Map<String, byte[]> expected = files(all)
        Map<String, byte[]> written = files(output)
        assert written.keySet() == expected.keySet()
        List<String> different = expected.keySet().findAll { !Arrays.equals(expected[it], written[it]) }.toList()
        assert different == []
        everyClassLoads(against)
        return true
    }

    // Loads every class of the output and has the JVM verify it, which finds a class that names one that is gone or
    // that no longer extends what it did, and every class an entry of an index names
    private void everyClassLoads(List<Path> against) {
        List<String> names = files(output).keySet().findAll { it.endsWith(".class") }.collect { it[0..<-6].replace((char) '/', (char) '.') }
        Set<String> indexed = files(output).keySet().findAll { it ==~ "META-INF/micronaut/[^/]+[.][^/]+/[^/]+" }
            .collect { it.substring(it.lastIndexOf("/") + 1) }.toSet()
        URL[] urls = ([output] + against).collect { it.toUri().toURL() } as URL[]
        new URLClassLoader(urls, getClass().classLoader).withCloseable { loader ->
            List<String> broken = []
            for (String name : names + indexed.findAll { !names.contains(it) }) {
                try {
                    // the JVM links a class, and so verifies it, before it says which methods it has
                    Class.forName(name, false, loader).declaredMethods
                } catch (ClassNotFoundException | LinkageError e) {
                    broken << "$name: $e".toString()
                }
            }
            assert broken == []
        }
    }

    private static Map<String, byte[]> files(Path directory) {
        Map<String, byte[]> files = new TreeMap<>()
        Files.walk(directory).withCloseable { walk ->
            walk.filter { Files.isRegularFile(it) }.forEach { Path file ->
                files[directory.relativize(file).toString().replace(File.separatorChar, (char) '/')] = Files.readAllBytes(file)
            }
        }
        return files
    }

    // Runs the application the output holds, and asks its bean for a price
    private double price(String name) {
        URLClassLoader loader = new URLClassLoader([output.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = null
        try {
            context = ApplicationContext.builder().classLoader(loader).properties(["micronaut.typescript.event-loops": 1]).start()
            return context.getBean(loader.loadClass("shop.Orders")).price(name)
        } finally {
            context?.close()
            loader.close()
        }
    }
}
