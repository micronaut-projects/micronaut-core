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
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor

/**
 * What the build says about a source that compiles and would not do at run time what it reads like: a bean the
 * runtime cannot reach, and state that every event loop has its own copy of.
 */
class BuildMessagesSpec extends AbstractTypeScriptTypeElementSpec {

    void "a bean that its module does not export fails the build"() {
        when:
        buildBeanDefinition("app", "Hidden", '''
import { Singleton } from "java:jakarta.inject";

@Singleton
class Hidden {
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("The class [app.Hidden] is a bean, but its module does not export it")

        and: "the message names the TypeScript source and the line the class is written on"
        e.message.contains("app/source.ts:5: The class [app.Hidden] is a bean")
    }

    void "a class that is no bean needs no export"() {
        expect:
        buildBeanDefinition("app", "Shown", '''
import { Singleton } from "java:jakarta.inject";

class Helper {
    help(): string {
        return "help";
    }
}

@Singleton
export class Shown {
    private readonly helper = new Helper();
}
''') != null
    }

    void "a bean is created by the name its module exports it with"() {
        given:
        ApplicationContext context = buildContext('''
import { Singleton } from "java:jakarta.inject";

@Singleton
class Renamed {
    name(): string {
        return "renamed";
    }
}

@Singleton
class Chosen {
    name(): string {
        return "default";
    }
}

export { Renamed as Other };
export default Chosen;
''')

        expect:
        getBean(context, "app.Renamed").name() == "renamed"
        getBean(context, "app.Chosen").name() == "default"

        cleanup:
        context.close()
    }

    void "a method that runs on every loop has no value to return"() {
        when:
        buildBeanDefinition("app", "Rates", '''
import { Singleton } from "java:jakarta.inject";
import { EveryLoop } from "java:io.micronaut.context.typescript";

@Singleton
export class Rates {
    @EveryLoop
    forget(sku: string): number {
        return sku.length;
    }
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("The method [forget] of [app.Rates] runs on every event loop, so it has no one value to return")
        // said at the method, in the source that declares it
        e.message.contains("app/source.ts:")
    }

    void "the type element visitors check a TypeScript class as they check a Java one"() {
        when: "the visitor that validates routes sees a route with a variable no parameter takes"
        buildBeanDefinition("app", "Books", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";

@Controller("/books")
export class Books {
    @Get("/{id}")
    find(name: string): string {
        return name;
    }
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains("The route declares a uri variable named [id], but no corresponding method argument is present")

        and: "and says where the method is written, as the visitor would for a Java source"
        e.message.contains("app/source.ts:7: The route declares")
    }

    void "a class whose objects are data can be created from the Java type that stands for it"() {
        when: "the module keeps the class to itself"
        buildBeanDefinition("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
class Book {
    constructor(readonly title: string) {
    }
}
''')

        then:
        RuntimeException unexported = thrown()
        unexported.message.contains("The objects of [app.Book] are data")
        unexported.message.contains("but its module does not export the class")

        when: "the constructor takes what no property keeps"
        buildBeanDefinition("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Book {
    readonly slug: string;

    constructor(readonly title: string, separator: string) {
        this.slug = title.replaceAll(" ", separator);
    }
}
''')

        then:
        RuntimeException parameter = thrown()
        parameter.message.contains("the parameter [separator] of its constructor is not a property of the class")

        when: "a property holds an object that stays on its event loop"
        buildBeanDefinition("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export class Printer {
    print(): void {
    }
}

@Introspected
export class Book {
    printers: Printer[] = [];

    constructor(readonly title: string) {
    }
}
''')

        then:
        RuntimeException held = thrown()
        held.message.contains("the property [printers] holds an object of a class that is not data")

        when: "a data class holds one through its type argument"
        buildBeanDefinition("app", "Book", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export class Printer {
    print(): void {
    }
}

@Introspected
export class Box<T> {
    constructor(readonly content: T) {
    }
}

@Introspected
export class Book {
    constructor(readonly title: string, readonly printer: Box<Printer>) {
    }
}
''')

        then:
        RuntimeException boxed = thrown()
        boxed.message.contains("the property [printer] holds an object of a class that is not data")
    }

    void "a field of a data class that a copy does not keep is pointed out"() {
        when:
        List<String> warnings = buildWarnings("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export class Printer {
    print(): void {
    }
}

@Introspected
export class Book {
    #opened = 0;
    private notes: string[] = [];
    private printer: Printer | null = null;
    private readonly formatter = new Printer();
    private listeners = new Map<string, () => void>();

    constructor(readonly title: string) {
    }

    getTitle(): string {
        return this.title.toUpperCase();
    }
}
''').findAll { it.contains("[app.Book]") }

        then: "a private name, and a field that holds what cannot be copied, unless the class sets it once"
        warnings.findAll { it.contains("is not copied") }.collect { it.substring(it.indexOf("the field [") + 11, it.indexOf("] is not copied")) }.sort() == ["#opened", "listeners", "printer"]
        warnings.find { it.contains("[#opened]") }.contains("nothing outside the class reads a private name")
        warnings.find { it.contains("[printer]") }.contains("it holds what is neither a value nor data")

        and: "a method Java cannot declare is pointed out too"
        warnings.any { it.contains("The method [getTitle]") && it.contains("is not one Java can call") && it.contains("source.ts:") }
    }

    void "a field of a singleton that a method assigns is pointed out"() {
        when:
        List<String> warnings = buildWarnings("app", '''
import { Singleton } from "java:jakarta.inject";
import { Prototype } from "java:io.micronaut.context.annotation";

@Singleton
export class Visits {
    private count = 0;
    private last: string | null = null;
    private readonly names = new Map<string, number>();
    private readonly seen: string[] = [];
    private readonly ledger = new Ledger();
    private started: number;
    static total = 0;
    #secret = 1;

    constructor(private limit: number, private readonly origin: string) {
        this.started = 1;
    }

    visit(name: string): number {
        this.last = name;
        this.names.set(name, 1);
        this.seen[0] = name;
        this.ledger.add(name);
        Visits.total++;
        this.#secret *= 2;
        if (this.limit === 0) {
            this.limit -= 1;
        }
        return ++this.count;
    }
}

export class Ledger {
    add(name: string): void {
    }
}

@Prototype
export class Draft {
    private text = "";
    static drafts = 0;

    append(more: string): void {
        this.text += more;
    }
}
''')

        then: "the fields a method assigns or changes the collection of, and not the ones only the constructor does, nor an object that is no collection"
        fieldsOf(warnings, "app.Visits") == ["#secret", "count", "last", "limit", "names", "seen", "total"]

        and: "an object that lives as long as its owner is the owner's business"
        fieldsOf(warnings, "app.Draft") == []

        and:
        warnings.find { it.contains("[count]") }.contains("every event loop has its own object of the bean")
        warnings.find { it.contains("[count]") }.contains("@LoopLocal")
        warnings.find { it.contains("[count]") }.contains(TypeScriptBeanDefinitionProcessor.LOOP_STATE_MESSAGES + "=false")
    }

    void "a field of a bean that has one object is not pointed out"() {
        expect:
        buildWarnings("app", '''
import { Singleton } from "java:jakarta.inject";
import { OneObject } from "java:io.micronaut.context.typescript";

@Singleton
@OneObject
export class Counter {
    private count = 0;

    next(): number {
        return ++this.count;
    }
}
''').findAll { it.contains("event loop") } == []
    }

    void "a field marked as local to the loop is not pointed out"() {
        expect:
        buildWarnings("app", '''
import { Singleton } from "java:jakarta.inject";
import { LoopLocal } from "java:io.micronaut.context.typescript";

@Singleton
export class Templates {
    @LoopLocal
    private compiled: string | null = null;

    render(): string {
        this.compiled ??= "compiled";
        return this.compiled;
    }
}
''').findAll { it.contains("event loop") } == []
    }

    void "a variable of a module that a function assigns is pointed out"() {
        when:
        List<String> warnings = buildWarnings("app", '''
import { Singleton } from "java:jakarta.inject";

let hits = 0;
let started = 0;
let label = "none";
const limits = new Map<string, number>();
/** The requests this loop has served: each loop counts its own. @LoopLocal */
let served = 0;
started = 1;

function rename(label: string): string {
    label = label.trim();
    return label;
}

@Singleton
export class Counter {
    hit(): number {
        let hits2 = 0;
        hits2++;
        limits.set("a", hits2);
        const local = () => {
            let started = 5;
            started += 1;
            return started;
        };
        local();
        served++;
        return ++hits;
    }

    name(): string {
        return rename(label);
    }
}
''')

        then: "what a module assigns as it loads, and what a function declares again, are left alone; a collection a function changes is pointed out"
        warnings.findAll { it.contains("of the module") }.collect { it.substring(it.indexOf('[') + 1, it.indexOf(']')) } == ["hits", "limits"]
        warnings.find { it.contains("[hits]") }.contains("Tag its documentation comment @LoopLocal")
        !warnings.any { it.contains("[served]") }
        warnings.find { it.contains("[hits]") }.contains("every event loop has its own copy of the module")

        and: "each names the source and the line the variable is declared on"
        warnings.find { it.contains("[hits]") } ==~ /(?s)app\/\w+\.ts:4: The variable \[hits] is assigned by a function.*/
        warnings.find { it.contains("[limits]") } ==~ /(?s)app\/\w+\.ts:7: The variable \[limits] is assigned by a function.*/
    }

    void "the messages about the state of a loop can be switched off"() {
        expect:
        buildWarnings("app", '''
import { Singleton } from "java:jakarta.inject";

let hits = 0;

@Singleton
export class Counter {
    private count = 0;

    hit(): number {
        hits++;
        return ++this.count;
    }
}
''', [(TypeScriptBeanDefinitionProcessor.LOOP_STATE_MESSAGES): "false"]).findAll { it.contains("event loop") } == []
    }

    private static List<String> fieldsOf(List<String> warnings, String type) {
        return warnings.findAll { it.contains("] of [" + type + "]") }
            .collect { it.substring(it.indexOf('[') + 1, it.indexOf(']')) }
            .sort()
    }

    void "an annotation written twice has to be repeatable"() {
        when:
        buildBeanDefinition("app", "Payments", '''
import { Singleton } from "java:jakarta.inject";
import { Requires } from "java:io.micronaut.context.annotation";
import { annotation } from "micronaut";

export const Audit = annotation<{ value: string }>();

@Singleton
@Requires({ property: "payments.enabled" })
@Requires({ property: "payments.audited" })
@Audit("security")
@Audit("billing")
export class Payments {
}
''')

        then: "a repeatable annotation of Java may be, and one that is not repeatable is refused"
        RuntimeException e = thrown()
        e.message.contains("The annotation [app.Audit] is written more than once on the class of [app.Payments], and is not repeatable")
        !e.message.contains("Requires")

        when: "it is written twice on a parameter of the constructor"
        buildBeanDefinition("app", "Payments", '''
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Audit = annotation<{ value: string }>();

@Singleton
export class Payments {
    constructor(@Audit("security") @Audit("billing") readonly name: string) {
    }
}
''')

        then:
        RuntimeException constructor = thrown()
        constructor.message.contains("The annotation [app.Audit] is written more than once on the parameter [name] of the constructor of [app.Payments], and is not repeatable")
    }

    void "an annotation that TypeScript declares is repeatable through a container it declares"() {
        when:
        def definition = buildBeanDefinition("app", "Payments", '''
import { Singleton } from "java:jakarta.inject";
import { Repeatable } from "java:java.lang.annotation";
import { annotation } from "micronaut";

class AuditsMembers {
    declare value: (typeof Audit)[];
}
export const Audits = annotation(AuditsMembers);

@Repeatable(Audits)
class AuditMembers {
    declare value: string;
}
export const Audit = annotation(AuditMembers);

@Singleton
@Audit("security")
@Audit("billing")
export class Payments {
}
''')

        then: "both occurrences are read, as Java reads a repeated annotation"
        definition.getAnnotationValuesByName("app.Audit")*.stringValue()*.orElse(null) == ["security", "billing"]
    }

    void "a class or an interface that extends itself is refused by the TypeScript compiler, before anything walks its supertypes"() {
        when: "two classes extend each other"
        List<String> classes = buildErrors("app", """
export class First extends Second {
}

export class Second extends First {
}
""")

        and: "an interface extends a class that implements the interface"
        List<String> mixed = buildErrors("app", """
export interface Shaped extends Shape {
}

export class Shape implements Shaped {
}
""")

        then:
        !classes.empty
        classes.every { it.contains("TS") }
        mixed.empty || mixed.every { it.contains("TS") }
    }

    void "an annotation the build cannot read is refused at its line: #message"() {
        when:
        List<String> errors = buildErrors("app", """import { Get } from "java:io.micronaut.http.annotation";
import { Named, Singleton } from "java:jakarta.inject";
import { annotated, annotation, javaInterface } from "micronaut";

$source
""")

        then:
        errors.size() == 1
        errors[0].contains("app/source.ts:$line: $message")

        where:
        line | message                                                        | source
        8    | "the value of an annotation member has to be a constant"       | """export class Books {
    // a comment is not where the member is
    @Get({
        uri: String(1)
    })
    find(): string { return ""; }
}"""
        10   | "the value of an annotation member has to be a constant"       | """export class Books {
    @Get({
        produces: [
            "text/plain",
            /* nor is this
             */ String(1)]
    })
    find(): string { return ""; }
}"""
        8    | "the decorator @MAIN is an annotation that is bound to a name" | """const MAIN = Named("main");

@Singleton
@MAIN
export class Books {
}"""
        7    | "annotated() puts annotations on an interface or an alias"     | """export class Book {
}
annotated<Book>(Singleton);"""
        6    | "the annotation Plain is declared by the annotations"          | """export const Plain = annotation(
    Object);"""
        7    | "the optional member of of the annotation Plain needs a default" | """export const Plain = annotation<{
    name: string;
    of?: typeof Named;
}>();"""
        7    | "the optional member of of the annotation Plain needs a default" | """class PlainMembers {
    declare name: string;
    declare of?: typeof Named;
}
export const Plain = annotation(PlainMembers);"""
        7    | "the class that declares the annotation Plain can only have properties" | """class PlainMembers {
    declare name: string;
    of(): string { return ""; }
}
export const Plain = annotation(PlainMembers);"""
        6    | "the members of an annotation are declared by a type literal"  | """export const Plain = annotation<
    Record<string, string>>();"""
        6    | "the interface Plain extends interfaces, which are named"      | """export const Plain = javaInterface(
    String(1) as any);"""
        8    | "the members of an annotation are written with their names and their values" | """const base = { uri: "/books" };
export class Books {
    @Get({
        ...base })
    find(): string { return ""; }
}"""
        8    | "the members of an annotation are written with their names and their values" | """const URI = "uri" as const;
export class Books {
    @Get({
        [URI]: "/books" })
    find(): string { return ""; }
}"""
        8    | "the value of an annotation member has to be a constant"       | """let uri = String(1);
export class Books {
    @Get({
        uri })
    find(): string { return ""; }
}"""
        10   | "the members of an annotation are written with their names and their values" | """export interface Book {
    title: string;
}
const base = { title: Singleton };
annotated<Book>({
    ...base });"""
        9    | "annotated() takes annotations, each written where it applies: MAIN" | """export interface Book {
    title: string;
}
const MAIN = Named("main");
annotated<Book>({ title: MAIN });"""
    }

    void "an annotation on a class that Java has no type for is refused at the class: #message"() {
        when:
        List<String> errors = buildErrors("app", """import { Get } from "java:io.micronaut.http.annotation";
import { Inject, Singleton } from "java:jakarta.inject";

$source
""")

        then:
        errors.size() == 1
        errors[0].contains("app/source.ts:$line: $message")

        where:
        line | message | source
        4    | "a class without a name has the annotation @Singleton, and Java has no type for it. Give the class a name" | """@Singleton
export default class {
}"""
        4    | "a class without a name has the annotation @Get, and Java has no type for it. Give the class a name" | """export default class {
    @Get("/")
    index(): string { return ""; }
}"""
        5    | "the class Engine of a namespace has the annotation @Singleton, and Java has no type for it. Declare the class at the top of the module, and export it" |
            """export namespace parts {
    @Singleton
    export class Engine {
    }
}"""
        5    | "the class Engine that is declared inside a function or a block has the annotation @Singleton, and Java has no type for it. Declare the class at the top" |
            """export function engine(): object {
    @Singleton
    class Engine {
    }
    return new Engine();
}"""
        7    | "the class Engine that is declared inside a function or a block has the annotation @Inject, and Java has no type for it. Declare the class at the top" |
            """@Singleton
export class Engines {
    engine(): object {
        class Engine {
            constructor(@Inject readonly name: string) {
            }
        }
        return new Engine("");
    }
}"""
    }

    void "a decorator of the application applies to any class"() {
        given:
        def context = buildContext('''
import { Singleton } from "java:jakarta.inject";

const seen: string[] = [];

function noted(type: Function): void {
    seen.push(type.name);
}

namespace parts {
    @noted
    export class Engine {
    }
}

@Singleton
export class Seen {
    all(): string {
        @noted
        class Inner {
        }
        return `${new parts.Engine() instanceof Inner} ${seen}`;
    }
}
''')

        expect:
        getBean(context, "app.Seen").all() == "false Engine,Inner"

        cleanup:
        context.close()
    }

    void "properties that are one property to Java are refused at the second: #first and #second"() {
        when:
        List<String> errors = buildErrors("app", """import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

export interface Base {
    $first: string;
}

export interface Event extends Base {
    id: string;
    $second: string;
}

@Introspected
export class Notice {
    $first: string = "";
    id: string = "";
    $second: string = "";
}

@Singleton
export class Events {
    find(): Event | null {
        return null;
    }
}
""")

        then:
        errors.size() == 2
        errors.any { it.contains("app/source.ts:10: The property [$name] of [app.Event] is the property [$other] to Java, which reads both with $getter(). Give one of them another name") }
        errors.any { it.contains("app/source.ts:17: The property [$name] of [app.Notice] is the property [$other] to Java, which reads both with $getter(). Give one of them another name") }

        where:
        first          | second      | other        | name        | getter
        "name"         | "Name"      | "name"       | "Name"      | "getName"
        '"event-type"' | "eventType" | "event-type" | "eventType" | "getEventType"
    }

    void "a type whose name the Java type cannot have is refused where it is declared: #declaration"() {
        when:
        List<String> errors = buildErrors("app", """import { Singleton } from "java:jakarta.inject";

$declaration

@Singleton
export class Names {
    find(): $name | null {
        return null;
    }
}
""")

        then:
        errors.size() == 1
        errors[0].contains("app/source.ts:3: The type [$name] needs a name that starts with a capital letter, as the Java type that stands for it has the same. Rename it")

        where:
        declaration                          | name
        "export interface point { x: number }" | "point"
        "export class engine {}"             | "engine"
        "class helper {}"                    | "helper"
        "export enum color { Red }"          | "color"
        'export type mode = "fast" | "slow"' | "mode"
        "export class \$Engine {}"           | "\$Engine"
        "export class _Engine {}"            | "_Engine"
    }

    void "a type parameter whose name Java cannot have is refused where it is declared: #name"() {
        when:
        List<String> errors = buildErrors("app", """import { Singleton } from "java:jakarta.inject";

export class Box<AB, $name> {
    constructor(readonly first: AB, readonly second: $name) {
    }
}

@Singleton
export class Boxes {
    of<AB, $name>(first: AB, second: $name): Box<AB, $name> {
        return new Box(first, second);
    }
}
""")

        then:
        errors.size() == 2
        errors[0].contains("app/source.ts:3: The type parameter [$name] of [app.Box] needs a name that has only letters, digits and underscores, and is no word of Java, "
            + "as the type parameter of Java that stands for it has the same. Rename it")
        errors[1].contains("app/source.ts:10: The type parameter [$name] of [app.Boxes.of] needs a name")

        where: "one Java reads as that of the other, one has a character Java does not have, and one is a word of Java"
        name << ["A\u200CB", "A\u00B7B", "native"]
    }

    void "a member of an enum that no constant of Java can stand for is refused"() {
        expect:
        buildErrors("app", """
export enum Sign {
    "+" = "plus",
    "-" = "minus"
}
""").any { it.contains("The member [+] of the enum [app.Sign] has a name that no constant of Java can have. Give it one of letters, digits and underscores") }
    }

    void "a type with a character in its name that Java ignores is refused where it is declared"() {
        when:
        List<String> errors = buildErrors("app", """import { Singleton } from "java:jakarta.inject";

@Singleton
export class Engine {
}

@Singleton
export class En\u200Cgine {
}
""")

        then:
        errors.size() == 1
        errors[0].contains("app/source.ts:8: The type [En\u200Cgine] needs a name that has only letters, digits and underscores, as the Java type that stands for it "
            + "has the same. Rename it")
    }

    void "an interface that nothing names may have any name"() {
        expect:
        buildErrors("app", """import { Singleton } from "java:jakarta.inject";

interface greeter {
    greet(): string;
}

@Singleton
export class Names {
    find(): string {
        const greeting: greeter = { greet: () => "Hello" };
        return greeting.greet();
    }
}
""").empty
    }

    void "a directory that is no Java package is refused where it declares a type: #directory"() {
        given:
        String source = """import { Singleton } from "java:jakarta.inject";

export class Engine {
}

@Singleton
export class Garage {
    engine(): Engine {
        return new Engine();
    }
}
"""

        when:
        List<String> errors = buildErrors(directory.replace('/', '.'), source)

        then:
        errors.size() == (refused ? 1 : 0)
        !refused || errors[0].contains("$directory/source.ts:3: The directory [$directory] is the package of the Java types that stand for what it declares, as [Engine], "
            + "so each part of it needs a name that starts with a small letter, has only letters, digits and underscores, and is no word of Java. Rename it")

        where:
        directory      | refused
        "app/Models"   | true
        "app/my-lib"   | true
        "app/_private" | true
        "app/default"  | true
        "app/2fa"      | true
        "app/a\u200Cb" | true
        "Models"       | false
        "app/v2_x"     | false
    }

    void "what is injected has a type in Java, or an annotation that says which bean it is: #member"() {
        when:
        List<String> errors = buildErrors("app", """import { Inject, Named, Singleton } from "java:jakarta.inject";

export namespace Parts {
    export class Engine {
    }
}

@Singleton
export class Petrol {
}

@Singleton
export class Diesel {
}

@Singleton
export class Vehicle {
    $member
}
""")

        then:
        errors.size() == (message == null ? 0 : 1)
        message == null || errors[0].contains("app/source.ts:18: $message is declared with a type that Java does not have, so Micronaut cannot tell the bean it is given. "
            + "Declare a class or an interface at the top of a module for it, or name the bean with a qualifier")

        where:
        member                                                        | message
        "constructor(readonly engine: Parts.Engine) {}"                                | "The parameter [engine] of the constructor of [app.Vehicle]"
        "constructor(readonly engine: Petrol | Diesel) {}"                             | "The parameter [engine] of the constructor of [app.Vehicle]"
        "@Inject install(engine: Parts.Engine): void {}"                               | "The parameter [engine] of the method [install] of [app.Vehicle]"
        "@Inject engine!: Parts.Engine;"                                               | "The field [engine] of [app.Vehicle]"
        "constructor(@Named('main') readonly engine: Parts.Engine) {}"                 | null
        "@Inject @Named('main') engine!: Parts.Engine;"                                | null
        "constructor(readonly engine: Petrol, readonly spare: Parts.Engine | null) {}" | null
        "engine?: Parts.Engine;"                                                       | null
    }
}
