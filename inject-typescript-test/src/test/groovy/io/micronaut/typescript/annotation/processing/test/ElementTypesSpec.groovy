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
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.PendingFeature

import java.time.Instant

/**
 * The elements of what only TypeScript can write: its types, its classes without a name, and the members the build
 * adds to a Java type, which are none of the source.
 */
class ElementTypesSpec extends AbstractTypeScriptTypeElementSpec {

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    void "the Java type of every type of TypeScript"() {
        when:
        Map<String, String> types = buildClassElement("app", '''
import type { bytes, int, long } from "micronaut";

export type Id = string;
export type Names = string[];
export type Maybe<T> = T | null;
export type Page<T> = { items: T[]; total: int };
export type Tree<T> = Map<string, T[]>;
export type Pair = [string, int];
export type Counts = { [name: string]: int };
export type Handler = (name: string) => number;

export class Test {
    text(): string { return ""; }
    literal(): "a" | "b" { return "a"; }
    numeric(): 1 | 2 { return 1; }
    template(): `x-${string}` { return "x-"; }
    number(): number { return 1; }
    integer(): int { return 1; }
    longer(): long { return 1; }
    flag(): boolean { return true; }
    big(): bigint { return 1n; }
    date(): Date { return new Date(); }
    raw(): bytes { throw new Error(); }
    nothing(): void { }
    anything(): any { return 1; }
    unsure(): unknown { return 1; }
    object(): object { return {}; }
    mixed(): string | number { return 1; }

    array(): string[] { return []; }
    readonlyArray(): readonly string[] { return []; }
    readonlyGeneric(): ReadonlyArray<string> { return []; }
    set(): Set<int> { return new Set(); }
    map(): Map<string, int> { return new Map(); }
    record(): Record<string, boolean> { return {}; }
    promise(): Promise<string> { throw new Error(); }
    generator(): AsyncIterable<string> { throw new Error(); }
    indexed(): { [name: string]: int } { return {}; }

    id(): Id { return ""; }
    names(): Names { return []; }
    maybe(): Maybe<int> { return null; }
    maybeText(): Maybe<string> { return null; }
    page(): Page<string> { return { items: [], total: 1 }; }
    tree(): Tree<string> { return new Map(); }
    pair(): Pair { return ["", 1]; }
    tuple(): [string, int] { return ["", 1]; }
    counts(): Counts { return {}; }
    handler(): Handler { return () => 1; }
}
''', "Test") { ClassElement test ->
            test.methods.collectEntries { [it.name, render(it.genericReturnType)] }
        }

        then: "the values"
        ["text", "literal", "template"].collect { types[it] }.unique() == ["java.lang.String"]
        ["number", "numeric"].collect { types[it] }.unique() == ["double"]
        types.integer == "int"
        types.longer == "long"
        types.flag == "boolean"
        types.big == "java.math.BigInteger"
        types.date == "java.time.Instant"
        types.raw == "byte[]"
        types.nothing == "void"

        and: "what Java has no type for"
        ["anything", "unsure", "object", "mixed"].collect { types[it] }.unique() == ["java.lang.Object"]

        and: "the containers, those that are read only as the others"
        ["array", "readonlyArray", "readonlyGeneric"].collect { types[it] }.unique() == ["java.util.List<java.lang.String>"]
        types.set == "java.util.Set<java.lang.Integer>"
        types.map == "java.util.Map<java.lang.String, java.lang.Integer>"
        types.record == "java.util.Map<java.lang.String, java.lang.Boolean>"
        types.promise == "java.util.concurrent.CompletionStage<java.lang.String>"
        types.generator == "org.reactivestreams.Publisher<java.lang.String>"

        and: "an alias is the type it names, with its type arguments. An alias of an object type is a Java type of its own"
        types.id == "java.lang.String"
        types.names == "java.util.List<java.lang.String>"
        types.maybe == "java.lang.Integer"
        types.maybeText == "java.lang.String"
        types.tree == "java.util.Map<java.lang.String, java.util.List<java.lang.String>>"
        types.page == "app.Page<java.lang.String>"

        and: "a tuple has no Java type, and an object type with an index signature is a map"
        ["pair", "tuple"].collect { types[it] }.unique() == ["java.lang.Object"]
        ["indexed", "counts"].collect { types[it] }.unique() == ["java.util.Map<java.lang.String, java.lang.Integer>"]
        types.handler == "java.lang.Object"
    }

    void "a generic alias of an object type has the properties of the type it is named with"() {
        expect:
        buildClassElement("app", '''
import type { int } from "micronaut";

export type Page<T> = { readonly items: T[]; total: int };

export class Test {
    page(): Page<string> {
        return { items: [], total: 1 };
    }
}
''', "Test") { ClassElement test ->
            ClassElement page = test.findMethod("page").get().genericReturnType
            assert page.name == "app.Page"
            assert page.beanProperties*.name == ["items", "total"]
            assert page.beanProperties[0].genericType.firstTypeArgument.get().name == "java.lang.String"
            assert page.beanProperties[0].isReadOnly()
            true
        }
    }

    @PendingFeature(reason = "The index signature of an interface or an object type with other properties is not read: what it holds is lost on the way to Java")
    void "an object type with properties and an index signature is no bean of the properties alone"() {
        expect:
        buildClassElement("app", '''
export type Mixed = { id: string; [key: string]: string };

export class Test {
    mixed(): Mixed {
        return { id: "1", other: "2" };
    }
}
''', "Test") { ClassElement test -> test.findMethod("mixed").get().returnType.name } in ["java.lang.Object", "java.util.Map"]
    }

    void "a bigint and a Date are what Java has for them where they are handed over"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";

@Introspected
export class Entry {
    constructor(readonly at: Date, readonly amount: bigint) {
    }
}

@Singleton
export class Ledger {
    big(value: bigint): bigint {
        return value * 2n;
    }

    later(at: Date): Date {
        return new Date(at.getTime() + 1000);
    }

    entry(entry: Entry): Entry {
        return new Entry(this.later(entry.at), this.big(entry.amount));
    }
}
''')
        def ledger = getBean(context, "app.Ledger")
        BigInteger big = new BigInteger("123456789012345678901234567890")
        Instant now = Instant.parse("2026-11-23T10:00:00Z")
        def entry = ledger.getClass().classLoader.loadClass("app.Entry").newInstance(now, big)

        expect:
        ledger.big(big) == big * 2
        ledger.later(now) == now.plusSeconds(1)
        ledger.entry(entry).at == now.plusSeconds(1)
        ledger.entry(entry).amount == big * 2

        cleanup:
        context.close()
    }

    void "a static member, a getter named isX, an overloaded method and an accessor as elements"() {
        expect:
        buildClassElement("app", '''
import type { int } from "micronaut";

export class Test {
    static count: int = 0;
    private name = "";
    #secret = "";

    static create(): Test {
        return new Test();
    }

    static get shared(): string {
        return "";
    }

    isActive(): boolean {
        return true;
    }

    get closed(): boolean {
        return false;
    }

    get label(): string {
        return this.name + this.#secret;
    }

    set label(label: string) {
        this.name = label;
    }

    overloaded(value: string): string;
    overloaded(value: int, other: int): string;
    overloaded(value: string | int, other?: int): string {
        return String(value) + other;
    }

    *items(): Generator<string> {
        yield "a";
    }

    private hidden(): void {
    }

    protected guarded(): void {
        this.hidden();
    }

    #secretly(): void {
    }

    native(): string {
        return "";
    }

    default(): string {
        return "";
    }
}
''', "Test") { ClassElement test ->
            Map<String, List<MethodElement>> methods = test.methods.groupBy { it.name }
            assert methods.create.size() == 1
            assert methods.create[0].isStatic()
            assert methods.create[0].returnType == test
            assert methods.isActive[0].returnType.name == "boolean"
            // an accessor is a method named as Java names one
            assert methods.isClosed[0].returnType.name == "boolean"
            assert methods.getLabel[0].returnType.name == "java.lang.String"
            assert methods.setLabel[0].parameters*.type*.name == ["java.lang.String"]
            // the one method that has the body stands for its overloads
            assert methods.overloaded.size() == 1
            assert methods.overloaded[0].parameters*.name == ["value", "other"]
            assert methods.overloaded[0].parameters[0].type.name == "java.lang.Object"
            assert methods.overloaded[0].parameters[1].isNullable()
            // what the class keeps to itself is nothing of Java, nor is a name Java cannot declare a method by
            assert !methods.keySet().any { it in ["hidden", "guarded", "#secretly", "native", "default"] }
            assert test.getEnclosedElements(ElementQuery.ALL_FIELDS).empty
            assert test.getEnclosedElements(ElementQuery.ALL_METHODS.onlyStatic())*.name.contains("create")
            true
        }
    }

    void "a data class with a getter named isX has the property it is for, and Java sees one of the two"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Task", '''
import { Introspected } from "java:io.micronaut.core.annotation";

@Introspected
export class Task {
    isDone = false;
    active = true;

    isActive(): boolean {
        return !this.active;
    }

    isLate(): boolean {
        return false;
    }
}
''')
        def task = introspection.instantiate()

        expect: "the getter of a property wins over a method of its name"
        introspection.propertyNames as List == ["isDone", "active"]
        introspection.getRequiredProperty("active", boolean).get(task)
        !introspection.getRequiredProperty("isDone", boolean).get(task)
        task.isActive()
    }

    void "a class without a name has no element, and one exported as the default has its own name"() {
        given:
        List<String> visited = []
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                visited << element.name
            }
        }]

        when:
        buildClassElement(["app/unnamed.ts": '''
export default class {
    greet(): string {
        return "";
    }
}
''', "app/named.ts": '''
export default class Named {
    greet(): string {
        return "";
    }
}

export const Expression = class {
    greet(): string {
        return "";
    }
};
'''], "Named") { it }

        then:
        visited == ["app.Named"]
    }

    void "the members the build adds to a Java type are none of the source, of a bean, of data, and of a class that extends a Java class"() {
        given:
        java('''
package added;

public class JavaBase {
    public String inherited() {
        return "java";
    }
}
''')
        Map<String, List<String>> seen = [:]
        visitors = [new TypeElementVisitor<Object, Object>() {
            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                seen[element.simpleName] = element.getEnclosedElements(ElementQuery.ALL_FIELD_AND_METHODS.includeHiddenElements().includeOverriddenMethods())*.name.sort() +
                    element.getEnclosedElements(ElementQuery.CONSTRUCTORS)*.parameters*.name*.toString()
            }
        }]
        buildClassElement("app", '''
import { ConfigurationProperties, Value } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";
import { JavaBase } from "java:added";

@Singleton
export class Bean {
    @Inject
    service!: ConversionService;
    @Value("${a:b}")
    value!: string;

    constructor(service: ConversionService) {
    }

    run(): void {
    }
}

@Introspected
export class Data {
    title = "";
    readonly fixed = "";

    constructor(readonly code: string) {
    }

    describe(): string {
        return "";
    }
}

@ConfigurationProperties("some")
export class Config {
    name = "";
}

export class Extending extends JavaBase {
    own(): string {
        return "";
    }
}

export class Failed extends Error {
    constructor(readonly reason: string) {
        super(reason);
    }
}

export interface Shape {
    label: string;
}

export enum Size {
    Small,
    Large
}

export class Uses {
    uses(shape: Shape): Size {
        return Size.Small;
    }
}
''', "Uses") { it }

        expect:
        seen.Bean == ["run", "service", "value", "[service]"]
        seen.Data == ["code", "describe", "fixed", "title", "[code]"]
        seen.Config == ["name", "[]"]
        seen.Extending.containsAll(["inherited", "own", "[]"])
        !seen.Extending.any { it.startsWith("micronaut") || it.contains("olyglot") }
        seen.Failed == ["reason", "[reason]"]
        seen.Shape == ["label", "[label]"]
        seen.Size.findAll { it.contains("js") }.empty
        seen.Uses == ["uses", "[]"]
    }

    private static String render(ClassElement type) {
        String dimensions = "[]" * type.arrayDimensions
        if (type.rawType || type.typeArguments.isEmpty()) {
            return type.name + dimensions
        }
        return type.name + "<" + type.typeArguments.values().collect { render(it) }.join(", ") + ">" + dimensions
    }
}
