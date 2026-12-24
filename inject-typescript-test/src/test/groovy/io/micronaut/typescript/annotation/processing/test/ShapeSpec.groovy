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
import io.micronaut.context.typescript.JsDataObject
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.type.Argument
import jakarta.validation.ConstraintViolationException
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.BlockingHttpClient
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer

import java.util.concurrent.TimeUnit

/**
 * Interfaces and aliases of object types that are data by their shape: they declare properties and no method, and a
 * signature names them. No decorator says so, since neither can carry one.
 */
class ShapeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String CUSTOMERS = '''\
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export interface Address {
    street: string;
    city: string;
}

interface Person {
    name: string;
    age: int;
}

export interface NewCustomer extends Person {
    readonly email?: string;
    addresses: Address[];
}

export type Receipt = {
    id: int;
    customer: NewCustomer;
    note: string | null;
};

interface Unused {
    x: number;
}

export interface Greeter {
    greet(name: string): string;
}

@Singleton
export class Customers {
    register(customer: NewCustomer): Receipt {
        return {
            id: customer.name.length,
            customer: { ...customer, name: customer.name.toUpperCase() },
            note: customer.email ?? null
        };
    }

    describe(receipt: Receipt): string {
        const plain = Object.getPrototypeOf(receipt) === Object.prototype;
        return `${plain} ${receipt.id} ${receipt.customer.addresses.map(address => address.city).join(",")}`;
    }

    async later(city: string): Promise<Address> {
        await Promise.resolve();
        return { street: "1 Main Street", city };
    }
}
'''

    void "an interface or an object type that a signature names and that has only properties is data"() {
        when:
        Map<String, String> sources = buildStubSources("app", CUSTOMERS)

        then: "its Java type keeps the properties, those of the interfaces it extends included, and is created with all of them"
        sources["app.NewCustomer"].contains("public class NewCustomer implements JsDataObject")
        sources["app.NewCustomer"].replaceAll(/\s+/, " ").contains('public NewCustomer(@JsonProperty("name") String name, @JsonProperty("age") int age, @JsonProperty("email") String email, @JsonProperty("addresses") List<Address> addresses)')
        sources["app.NewCustomer"].contains("public String getName()")
        sources["app.Receipt"].contains("public class Receipt implements JsDataObject")

        and: "an object of it in JavaScript is a plain object"
        sources["app.NewCustomer"].contains("loop.newObject()")
        !sources["app.NewCustomer"].contains("exported(")

        and: "a shape is data because a shape that is data holds it"
        sources["app.Address"].contains("public class Address implements JsDataObject")

        and: "a shape no signature names has no Java type, since a later source set may name it, and an interface with a method is one"
        !sources.containsKey("app.Unused")
        !sources.containsKey("app.Person")
        sources["app.Greeter"].contains("public interface Greeter")
    }

    void "Java sees nothing of properties a class implements, and has a type for what a type argument or a bound names"() {
        when:
        Map<String, String> sources = buildStubSources("app", '''\
import { Singleton } from "java:jakarta.inject";

interface Named {
    name: string;
}

interface Tagged {
    tag: string;
}

interface Dated {
    year: number;
}

export interface Source<T> {
    size(): number;
}

@Singleton
export class Shelf implements Named, Source<Dated> {
    name = "shelf";

    size(): number {
        return 0;
    }
}

export class Labels<T extends Tagged> {
    count(): number {
        return 0;
    }
}
''')

        then: "the class implements the Java interface, and not the properties"
        !sources.containsKey("app.Named")
        sources["app.Shelf"].contains("implements Source<Dated>")
        !sources["app.Shelf"].contains("Named")

        and: "what it passes as a type argument is data"
        sources["app.Dated"].contains("public class Dated implements JsDataObject")

        and: "as is what bounds a type variable"
        sources["app.Tagged"].contains("public class Tagged implements JsDataObject")
        sources["app.Labels"].contains("Labels<T extends Tagged>")
    }

    void "a shape has an introspection without a decorator"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("app", "NewCustomer", CUSTOMERS)

        then:
        introspection.propertyNames as List == ["name", "age", "email", "addresses"]
        introspection.constructorArguments*.name == ["name", "age", "email", "addresses"]
        introspection.getRequiredProperty("email", String).isNullable()
        introspection.getRequiredProperty("email", String).isReadOnly()
        !introspection.getRequiredProperty("name", String).isReadOnly()

        and: "and is written and read as JSON where Micronaut Serialization is used"
        introspection.hasStereotype("io.micronaut.core.annotation.Introspected")
        introspection.hasStereotype("io.micronaut.serde.annotation.Serdeable")
    }

    void "a shape is copied between Java and a plain object of JavaScript"() {
        given:
        ApplicationContext context = buildContext(CUSTOMERS)
        def customers = getBean(context, "app.Customers")
        ClassLoader classLoader = customers.class.classLoader
        def address = classLoader.loadClass("app.Address").newInstance("2 Side Road", "Oslo")
        def customer = classLoader.loadClass("app.NewCustomer").newInstance("Ann", 30, null, [address])

        when: "Java hands a shape to TypeScript and is handed another back"
        def receipt = customers.register(customer)

        then: "what comes back is the Java type of the alias, with what it holds copied too"
        receipt.class.name == "app.Receipt"
        receipt instanceof JsDataObject
        receipt.id == 3
        receipt.note == null
        receipt.customer.class.name == "app.NewCustomer"
        receipt.customer.name == "ANN"
        receipt.customer.age == 30
        receipt.customer.addresses*.city == ["Oslo"]

        and: "TypeScript was given a plain object"
        customers.describe(receipt) == "true 3 Oslo"

        and: "a promise settles with a copy"
        customers.later("Bergen").toCompletableFuture().get(5, TimeUnit.SECONDS).city == "Bergen"

        cleanup:
        context?.close()
    }

    void "a shape that extends a generic shape has its properties with the types it names"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export interface Book {
    title: string;
}

interface Page<T> {
    items: T[];
    first: T | null;
    total: int;
}

export interface BookPage extends Page<Book> {
    query: string;
}

interface Counted<T> extends Page<T> {
    counts: Record<string, T>;
}

export interface Tally extends Counted<number> {
}

@Singleton
export class Shelf {
    page(query: string): BookPage {
        const items = [{ title: `${query} one` }, { title: `${query} two` }];
        return { items, first: items[0], total: items.length, query };
    }

    titles(page: BookPage): string {
        return page.items.map(book => book.title).join(", ");
    }

    tally(): Tally {
        return { items: [1, 2], first: 1, total: 2, counts: { a: 1 } };
    }
}
'''
        ApplicationContext context = buildContext(source)
        def shelf = getBean(context, "app.Shelf")
        Map<String, String> stubs = buildStubSources("app", source)

        when:
        def page = shelf.page("go")

        then: "what the interface it extends declares with a type variable has the type the shape names for it"
        page.items*.getClass()*.name == ["app.Book", "app.Book"]
        page.first.title == "go one"
        page.total == 2
        shelf.titles(page) == "go one, go two"
        stubs["app.BookPage"].contains("List<Book> items")
        stubs["app.BookPage"].contains("Book first")

        and: "through two interfaces, and for a number"
        shelf.tally().items == [1.0d, 2.0d]
        shelf.tally().counts == [a: 1.0d]
        stubs["app.Tally"].contains("List<Double> items")

        cleanup:
        context.close()
    }

    void "an object type written in place is a shape, named after where it is written"() {
        given:
        String source = '''\
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Library {
    private readonly titles = ["Go", "Rust"];

    summary(): { total: int; newest: { title: string; pages?: int } | null } {
        return { total: this.titles.length, newest: { title: this.titles[1] } };
    }

    search(filter: { text: string; limit?: int }): string[] {
        return this.titles.filter(title => title.toLowerCase().includes(filter.text)).slice(0, filter.limit ?? 10);
    }

    async all(): Promise<{ title: string }[]> {
        return this.titles.map(title => ({ title }));
    }

    untyped(): { [key: string]: string } {
        return { a: "b" };
    }
}
'''
        ApplicationContext context = buildContext(source)
        def library = getBean(context, "app.Library")
        Map<String, String> stubs = buildStubSources("app", source)

        when:
        def summary = library.summary()

        then: "what a method returns is a Java type of its own, and so is a type written inside it"
        summary.getClass().name == "app.LibrarySummaryResult"
        summary.total == 2
        summary.newest.getClass().name == "app.LibrarySummaryResultNewest"
        summary.newest.title == "Rust"
        summary.newest.pages == null

        and: "a parameter is one too, which Java creates and TypeScript reads as a plain object"
        library.search(context.classLoader.loadClass("app.LibrarySearchFilter").newInstance("u", null)) == ["Rust"]

        and: "inside a promise and a list"
        library.all().toCompletableFuture().get(5, TimeUnit.SECONDS)*.title == ["Go", "Rust"]
        stubs.keySet().containsAll(["app.LibrarySummaryResult", "app.LibrarySummaryResultNewest", "app.LibrarySearchFilter", "app.LibraryAllResult"])

        and: "a type that is more than properties is left as it was"
        library.untyped() == [a: "b"]

        cleanup:
        context.close()
    }

    void "a shape carries the annotations a call puts on it and on its properties"() {
        given:
        String source = '''\
import { Singleton, Named } from "java:jakarta.inject";
import { Valid } from "java:jakarta.validation";
import { Min, NotBlank, Size } from "java:jakarta.validation.constraints";
import { annotated } from "micronaut";
import type { int } from "micronaut";

interface Titled {
    title: string;
}

export interface NewBook extends Titled {
    pages: int;
    tags: string[];
}

export type Loan = {
    reader: string;
    days: int;
};

annotated<Titled>({ title: [NotBlank, Named("book_title")] });
annotated<NewBook>(Named("book"), { pages: Min(1), tags: Size({ max: 2 }) });
annotated<Loan>({ reader: NotBlank, days: [Min(1)] });

@Singleton
export class Desk {
    describe(@Valid book: NewBook): string {
        return `${book.title} (${book.pages})`;
    }

    lend(@Valid loan: Loan): string {
        return `${loan.reader} for ${loan.days}`;
    }
}
'''
        ApplicationContext context = buildContext(source, [:], true)
        CompiledIntrospections.register(context)
        def desk = getBean(context, "app.Desk")
        Class<?> book = context.classLoader.loadClass("app.NewBook")
        Class<?> loan = context.classLoader.loadClass("app.Loan")
        BeanIntrospection introspection = buildBeanIntrospection("app", "NewBook", source)

        expect: "the annotations are those of the type and of its properties, also of one the shape has from another"
        introspection.stringValue("jakarta.inject.Named").get() == "book"
        introspection.getRequiredProperty("title", String).stringValue("jakarta.inject.Named").get() == "book_title"
        introspection.getRequiredProperty("pages", int).hasStereotype("jakarta.validation.Constraint")

        and: "data that keeps to the constraints reaches TypeScript"
        desk.describe(book.newInstance("Dune", 412, ["a"])) == "Dune (412)"
        desk.lend(loan.newInstance("Sam", 7)) == "Sam for 7"

        when: "a shape breaks them"
        desk.describe(book.newInstance(" ", 0, ["a", "b", "c"]))

        then: "the call is refused before any TypeScript runs"
        ConstraintViolationException refused = thrown()
        refused.constraintViolations*.propertyPath*.toString().sort() == ["describe.book.pages", "describe.book.tags", "describe.book.title"]

        when: "and an alias of an object type"
        desk.lend(loan.newInstance("", 0))

        then:
        ConstraintViolationException alias = thrown()
        alias.constraintViolations*.propertyPath*.toString().sort() == ["lend.loan.days", "lend.loan.reader"]

        cleanup:
        context?.close()
    }

    void "a controller takes and returns shapes as JSON"() {
        given:
        ApplicationContext context = buildContext('''\
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

interface Address {
    street: string;
    city: string;
}

interface NewCustomer {
    name: string;
    age: int;
    addresses: Address[];
}

type Receipt = {
    id: int;
    customer: NewCustomer;
    cities: string[];
};

@Controller("/customers")
export class CustomerController {
    @Post("/")
    create(@Body customer: NewCustomer): Receipt {
        return { id: customer.age + 1, customer, cities: customer.addresses.map(address => address.city) };
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        CompiledIntrospections.register(context)
        EmbeddedServer server = context.getBean(EmbeddedServer).start()
        BlockingHttpClient client = context.createBean(HttpClient, server.URL).toBlocking()
        Map customer = [name: "Ann", age: 30, addresses: [[street: "2 Side Road", city: "Oslo"], [street: "1 Main Street", city: "Bergen"]]]

        expect: "interfaces the module keeps to itself are enough for a body and an answer"
        client.retrieve(HttpRequest.POST("/customers", customer), Map) == [id: 31, customer: customer, cities: ["Oslo", "Bergen"]]

        cleanup:
        client?.close()
        context?.close()
    }

    void "an interface that declares methods of Object, getClass among them, is a Java interface without them"() {
        given:
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";

interface Reflected {
    getClass(): unknown;
    hashCode(): number;
    toString(): string;
    name(): string;
}

export class Named implements Reflected {
    getClass(): unknown {
        return "Named";
    }

    hashCode(): number {
        return 7;
    }

    toString(): string {
        return "named";
    }

    name(): string {
        return "a name";
    }
}

@Singleton
export class Namer {
    describe(named: Reflected): string {
        return `${named.name()} ${named.toString()} ${named.hashCode()}`;
    }

    describeNew(): string {
        return this.describe(new Named());
    }
}
''')

        expect: "the build compiles, and the methods are called as TypeScript declares them"
        getBean(context, "app.Namer").describeNew() == "a name named 7"

        cleanup:
        context?.close()
    }

    void "annotated() for a class is refused"() {
        when:
        buildContext('''\
import { NotBlank } from "java:jakarta.validation.constraints";
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotated } from "micronaut";

@Introspected
export class Book {
    title = "";
}

annotated<Book>({ title: NotBlank });
''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("[Book] is a class, which carries its annotations as decorators")
    }

    void "an alias that writes object types inside another type is what that type is, exported or not: '#exported'"() {
        given:
        String source = """
import { Body, Controller, Get, Post } from "java:io.micronaut.http.annotation";

${exported}type Shape = { kind: "circle"; radius: number } | { kind: "square"; side: number };
${exported}type Rows = { id: string }[];
${exported}type Tagged = { id: string } & { tag: string };
${exported}type Status = "OK" | (string & {});
${exported}type ById = { [id: string]: { name: string } };

@Controller("/shapes")
export class Shapes {
    @Get("/shape")
    shape(): Shape {
        return { kind: "circle", radius: 2 };
    }

    @Get("/rows")
    rows(): Rows {
        return [{ id: "a" }, { id: "b" }];
    }

    @Get("/tagged")
    tagged(): Tagged {
        return { id: "a", tag: "new" };
    }

    @Get("/by-id")
    byId(): ById {
        return { a: { name: "Ann" } };
    }

    @Get({ value: "/status/{status}", produces: "text/plain" })
    status(status: Status): Status {
        return status;
    }

    @Post("/area")
    area(@Body shape: Shape): number {
        return shape.kind === "circle" ? shape.radius * 3 : shape.side * shape.side;
    }

    @Post("/ids")
    ids(@Body rows: Rows): string[] {
        return rows.map(row => row.id);
    }
}
"""

        when:
        String shapes = buildStubSources("app", source)["app.Shapes"]

        then: "Java has no type for a union or an intersection, and has a list and a map"
        shapes.contains("public Object shape()")
        shapes.contains("public List<Object> rows()")
        shapes.contains("public Object tagged()")
        shapes.contains("public Map<String, Object> byId()")
        shapes.contains("public Object status(Object status)")
        shapes.contains("public double area(Object shape)")
        shapes.contains("public List<String> ids(List<Object> rows)")

        when:
        ApplicationContext context = buildContext(source, ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        BlockingHttpClient client = context.createBean(HttpClient, context.getBean(EmbeddedServer).start().URL).toBlocking()

        then:
        client.retrieve(HttpRequest.GET("/shapes/shape"), Map) == [kind: "circle", radius: 2]
        client.retrieve(HttpRequest.GET("/shapes/rows"), Argument.listOf(Map)) == [[id: "a"], [id: "b"]]
        client.retrieve(HttpRequest.GET("/shapes/tagged"), Map) == [id: "a", tag: "new"]
        client.retrieve(HttpRequest.GET("/shapes/by-id"), Map) == [a: [name: "Ann"]]
        client.retrieve(HttpRequest.GET("/shapes/status/LATE").accept("text/plain")) == "LATE"
        client.retrieve(HttpRequest.POST("/shapes/area", [kind: "square", side: 3]), Double) == 9
        client.retrieve(HttpRequest.POST("/shapes/ids", [[id: "a"], [id: "b"]]), Argument.listOf(String)) == ["a", "b"]

        cleanup:
        client?.close()
        context?.close()

        where:
        exported << ["export ", ""]
    }

    void "the declarations of one interface, and of one enum, are one type"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";
import { Nullable } from "java:io.micronaut.core.annotation";
import { annotated } from "micronaut";
import type { int } from "micronaut";

interface Named {
    name: string;
}

interface Dated {
    year: int;
}

export interface Book extends Named {
    pages: int;
}

export interface Book extends Dated {
    pages: int;
    subtitle: string;
}
annotated<Book>({ subtitle: Nullable });

export interface Greeter {
    greet(name: string): string;
}

export interface Greeter {
    leave(name: string): string;
}

export enum Size {
    Small = "s"
}

export enum Size {
    ExtraLarge = "xl"
}

@Singleton
export class Library implements Greeter {
    greet(name: string): string {
        return `Hello ${name}`;
    }

    leave(name: string): string {
        return `Bye ${name}`;
    }

    title(book: Book): string {
        return `${book.name} ${book.year} ${book.pages} ${book.subtitle}`;
    }

    larger(size: Size): Size {
        return size === Size.Small ? Size.ExtraLarge : size;
    }
}
''')
        Class<?> size = context.classLoader.loadClass("app.Size")
        BeanIntrospection book = getIntrospection(context, "app.Book")
        def library = getBean(context, "app.Library")

        expect: "the properties of both, each once"
        book.propertyNames as List == ["name", "year", "pages", "subtitle"]
        book.getRequiredProperty("subtitle", String).nullable
        library.title(book.instantiate("Emma", 1815, 1036, "A Novel")) == "Emma 1815 1036 A Novel"

        and: "the methods of both"
        context.classLoader.loadClass("app.Greeter").declaredMethods*.name as Set == ["greet", "leave"] as Set
        context.classLoader.loadClass("app.Greeter").isInstance(library)

        and: "the constants of both"
        size.enumConstants*.name() == ["SMALL", "EXTRA_LARGE"]
        library.larger(size.enumConstants[0]) == size.enumConstants[1]

        cleanup:
        context.close()
    }

    void "a property has the name TypeScript gives it, whether Java can have the name or not"() {
        given:
        ApplicationContext context = buildContext('''
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

export interface Schema {
    $id: string;
    _id: string;
    $ref?: string;
    "event-type": string;
    class: string;
    default: boolean;
    "1st": int;
    $meta: { "content-type": string; $size: int };
}

@Serdeable
export class Event {
    "event-type": string = "none";
    $level: int = 1;
    class: string = "";

    constructor(public $id: string) {
    }

    $describe($prefix: string): string {
        return `${$prefix}${this.$id} ${this["event-type"]} ${this.$level} ${this.class}`;
    }
}

@Controller("/names")
export class Names {
    @Post("/schema")
    schema(@Body schema: Schema): Schema {
        return { ...schema, $id: `${schema.$id}!`, "event-type": schema["event-type"].toUpperCase(), "1st": schema["1st"] + 1,
            $meta: { "content-type": schema.$meta["content-type"], $size: schema.$meta.$size * 2 } };
    }

    @Post("/event")
    event(@Body event: Event): Event {
        const copy = new Event(event.$id);
        copy.class = event.class;
        copy["event-type"] = event["event-type"];
        copy.$level = event.$level + 1;
        return copy;
    }
}
''', ["micronaut.server.port": -1, "micronaut.netty.event-loops.default.num-threads": 1], true)
        CompiledIntrospections.register(context)
        BlockingHttpClient client = context.createBean(HttpClient, context.getBean(EmbeddedServer).start().URL).toBlocking()

        expect: "JSON has the names of TypeScript"
        client.retrieve(HttpRequest.POST("/names/schema", ['$id': "a", "_id": "b", '$ref': "c", "event-type": "d", "class": "e", "default": true, "1st": 1,
                                                           '$meta': ["content-type": "text", '$size': 2]]), Map) ==
            ['$id': "a!", "_id": "b", '$ref': "c", "event-type": "D", "class": "e", "default": true, "1st": 2, '$meta': ["content-type": "text", '$size': 4]]
        client.retrieve(HttpRequest.POST("/names/event", ['$id': "a", "class": "b", "event-type": "c", '$level': 3]), Map) ==
            ['$id': "a", "class": "b", "event-type": "c", '$level': 4]

        when: "Java reads and writes them by accessors it can have"
        def event = context.classLoader.loadClass("app.Event").newInstance("a")
        event.setEventType("c")
        event.setClass("b")

        then:
        event.getEventType() == "c"
        event.getClass_() == "b"
        event.'get$id'() == "a"
        event.'$describe'("> ") == "> a c 1 b"

        and: "and its introspection by the names of TypeScript"
        getIntrospection(context, "app.Schema").propertyNames as List == ['$id', "_id", '$ref', "event-type", "class", "default", "1st", '$meta']
        getIntrospection(context, "app.Event").getRequiredProperty("event-type", String).get(event) == "c"

        cleanup:
        client.close()
        context.close()
    }

    void "a type of a namespace is an object to Java, as any type it has none for is"() {
        given:
        String source = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

export namespace Parts {
    export interface Wheel {
        size: number;
    }

    export class Engine {
        go(): string {
            return "running";
        }
    }

    export enum Fuel {
        Gas = "gas"
    }
}

export class Tank {
    constructor(readonly options: Tank.Options) {
    }
}

export namespace Tank {
    export interface Options {
        size: number;
    }
}

@Singleton
export class Garage extends Parts.Engine {
    @Executable
    wheels(size: number): Parts.Wheel[] {
        return [{ size }];
    }

    @Executable
    engine(): Parts.Engine {
        return new Parts.Engine();
    }

    @Executable
    start(fuel: Parts.Fuel): string {
        return `${this.engine().go()} on ${fuel} of ${new Tank({ size: 5 }).options.size}`;
    }
}
'''

        when:
        Map<String, String> sources = buildStubSources("app", source)

        then:
        sources["app.Garage"].contains("public List<Object> wheels(double size)")
        sources["app.Garage"].contains("public Object engine()")
        sources["app.Garage"].contains("public String start(Object fuel)")
        sources["app.Tank"].contains("public Tank(Object options)")

        when:
        ApplicationContext context = buildContext(source)
        def garage = getBean(context, "app.Garage")

        then:
        garage.wheels(2)*.size == [2]
        garage.start("gas") == "running on gas of 5"

        cleanup:
        context?.close()
    }
}
