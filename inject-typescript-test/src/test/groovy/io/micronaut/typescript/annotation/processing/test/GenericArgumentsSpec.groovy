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
import io.micronaut.core.type.Argument
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.inject.BeanDefinition
import spock.lang.PendingFeature

import static io.micronaut.inject.test.Placeholders.bounds
import static io.micronaut.inject.test.TypeArguments.render

/**
 * The type arguments of injection points, of methods, of properties and of supertypes, as a TypeScript source
 * declares them.
 */
class GenericArgumentsSpec extends AbstractTypeScriptTypeElementSpec {

    private static Map<String, Argument<?>> byName(Argument<?>[] arguments) {
        return arguments.collectEntries { [it.name, it] }
    }

    private static Map<String, Argument<?>> method(BeanDefinition<?> definition, String name) {
        return byName(definition.executableMethods.find { it.methodName == name }.arguments)
    }

    private static Argument<?> type(Class<?> type, Argument<?>... typeArguments) {
        return Argument.of(type, (String) null, typeArguments)
    }

    private static final String SHAPES = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { Comparable, Number } from "java:java.lang";
import type { int, long } from "micronaut";

export interface Payment {
    pay(): void;
}

export interface Event<T> {
    of(value: T): void;
}

@Singleton
export class Bean<T extends Comparable<T>, S extends Payment, U> {
    @Executable
    first(FIRST): void {
    }

    @Executable
    second(FIRST): void {
    }
}

@Singleton
export class Other<T extends Payment, S extends Comparable<S>, U extends Comparable<U>> {
    @Executable
    other(recursive: T[], bounded: S[], none: U[]): void {
    }
}

@Singleton
export class Linked<T extends U, U extends Comparable<U>> {
    @Executable
    linked(variable: T, list: T[], bound: U, map: Map<T, U>, reversed: Map<U, T>): void {
    }
}

@Singleton
export class Mutual<X extends Comparable<Y>, Y extends Comparable<X>> {
    @Executable
    mutual(variable: X, list: X[], other: Y, map: Map<Y, X>): void {
    }
}
'''.replace("FIRST", '''object: object[], recursive: T[], bounded: S[], none: U[], nested: Map<string, int[]>, longToString: Map<long, string>, stringToLong: Map<string, long>,
        recursiveTwice: Map<T, T>, recursiveThenNested: Map<T, T[]>, recursiveVariable: T, boundedVariable: S, noneVariable: U, text: string, event: Event<S>, set: Set<string>''')

    void "each shape a parameter is written as is told apart, and the same one again is the same type"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", SHAPES)
        def first = method(definitions['$Bean$Definition'], "first")
        def second = method(definitions['$Bean$Definition'], "second")
        def other = method(definitions['$Other$Definition'], "other")

        expect:
        first.collectEntries { name, argument -> [name, render(argument)] } == [
            object             : "List<Object>",
            recursive          : "List<T extends Comparable<T extends Comparable>>",
            bounded            : "List<S extends Payment>",
            none               : "List<U extends Object>",
            nested             : "Map<String, List<Integer>>",
            longToString       : "Map<Long, String>",
            stringToLong       : "Map<String, Long>",
            recursiveTwice     : "Map<T extends Comparable<T extends Comparable>, T extends Comparable<T extends Comparable>>",
            recursiveThenNested: "Map<T extends Comparable<T extends Comparable>, List<T extends Comparable<T extends ...>>>",
            recursiveVariable  : "T extends Comparable<T extends Comparable>",
            boundedVariable    : "S extends Payment",
            noneVariable       : "U extends Object",
            text               : "String",
            event              : "Event<S extends Payment>",
            set                : "Set<String>"]
        first.findAll { it.value.isUnresolvedTypeVariable() }.keySet() == ["recursiveVariable", "boundedVariable", "noneVariable"] as Set
        first.values().every { !it.isWildcard() }

        and: "compiled again"
        first.every { name, argument ->
            argument.equalsStructure(second[name]) && second[name].equalsStructure(argument) && argument.structureHashCode() == second[name].structureHashCode()
        }

        and: "and a different one is another type"
        first.every { name, argument -> second.every { otherName, otherArgument -> name == otherName || !argument.equalsStructure(otherArgument) } }
        first.values().collect { it.structureHashCode() }.toSet().size() == first.size()

        and: "a variable of the same name is the same only where its bounds are"
        !first.recursive.equalsStructure(other.recursive)
        !first.bounded.equalsStructure(other.bounded)
        !first.none.equalsStructure(other.none)

        and: "the variable is the same wherever it is written"
        first.recursive.typeParameters[0].equalsStructure(first.recursiveVariable)
        first.recursiveTwice.typeParameters.every { it.isUnresolvedTypeVariable() && it.equalsStructure(first.recursiveVariable) }
        first.recursiveThenNested.typeParameters[1].equalsStructure(first.recursive)

        and: "as built by hand"
        first.object.equalsStructure(type(List, type(Object)))
        first.nested.equalsStructure(type(Map, type(String), type(List, type(Integer))))
        !first.longToString.equalsStructure(type(Map, type(String), type(Long)))
    }

    void "variables that bound each other are the same wherever they are written"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", SHAPES)
        def linked = method(definitions['$Linked$Definition'], "linked")
        def mutual = method(definitions['$Mutual$Definition'], "mutual")

        expect:
        linked.list.typeParameters[0].equalsStructure(linked.variable)
        linked.map.typeParameters[0].equalsStructure(linked.variable)
        linked.map.typeParameters[1].equalsStructure(linked.bound)
        linked.reversed.typeParameters[0].equalsStructure(linked.bound)
        linked.reversed.typeParameters[1].equalsStructure(linked.variable)
        ((GenericPlaceholder<?>) ((GenericPlaceholder<?>) linked.variable).bounds[0]).variableName == "U"

        and:
        mutual.list.typeParameters[0].equalsStructure(mutual.variable)
        mutual.map.typeParameters[0].equalsStructure(mutual.other)
        mutual.map.typeParameters[1].equalsStructure(mutual.variable)
        !mutual.variable.equalsStructure(mutual.other)
    }

    void "the shapes of a Java signature that a class inherits, with what it binds"() {
        given:
        java('''
package beside;

import io.micronaut.context.annotation.Executable;
import java.util.List;
import java.util.Map;

public interface StructureContract<T extends Comparable<T>, U> {
    @Executable
    default void first(List raw, List<?> unbounded, List<Object> object, List<? extends Number> upper, List<? super Integer> lower, List<T> recursive, List<U> none,
                       Map<String, List<? extends Number>> nested, Map<T, T> recursiveTwice, String[] array, List<T>[] arrayOfParameterized, U noneVariable, T type) {
    }

    @Executable
    default void second(List raw, List<?> unbounded, List<Object> object, List<? extends Number> upper, List<? super Integer> lower, List<T> recursive, List<U> none,
                        Map<String, List<? extends Number>> nested, Map<T, T> recursiveTwice, String[] array, List<T>[] arrayOfParameterized, U noneVariable, T type) {
    }
}
''')
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { StructureContract } from "java:beside";
import { Singleton } from "java:jakarta.inject";

export class Book {
    title = "";
}

@Singleton
export class Open<U> implements StructureContract.Required<string, U> {
}

@Singleton
export class Bound implements StructureContract.Required<string, Book> {
}
''')
        // a compiled interface does not keep the names of its parameters
        List<String> names = ["raw", "unbounded", "object", "upper", "lower", "recursive", "none", "nested", "recursiveTwice", "array", "arrayOfParameterized", "noneVariable", "type"]
        def arguments = { String name, String method -> [names, definitions[name].executableMethods.find { it.methodName == method }.arguments as List].transpose().collectEntries { [it[0], it[1]] } }
        def first = arguments('$Open$Definition', "first")
        def second = arguments('$Open$Definition', "second")
        def bound = arguments('$Bound$Definition', "first")

        expect:
        first.collectEntries { name, argument -> [name, render(argument)] } == [
            raw                 : "List!raw<E extends Object>",
            unbounded           : "List<?>",
            object              : "List<Object>",
            upper               : "List<? extends Number>",
            lower               : "List<? super Integer>",
            recursive           : "List<String>",
            none                : "List<U extends Object>",
            nested              : "Map<String, List<? extends Number>>",
            recursiveTwice      : "Map<String, String>",
            array               : "String[]",
            arrayOfParameterized: "List[]<String>",
            noneVariable        : "U extends Object",
            type                : "String"]
        first.every { name, argument -> argument.equalsStructure(second[name]) && argument.structureHashCode() == second[name].structureHashCode() }

        and: "a variable the class leaves open is not what another class binds it to"
        render(bound.none) == "List<Book>"
        render(bound.noneVariable) == "Book"
        !first.none.equalsStructure(bound.none)

        and: "the component of an array keeps its type arguments"
        first.array.componentType().equalsStructure(first.type)
        first.arrayOfParameterized.componentType().equalsStructure(first.recursive)
        first.recursive.arrayType().equalsStructure(first.arrayOfParameterized)
    }

    void "the properties of a generic data class, whose variables keep their names and their bounds"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Comparable } from "java:java.lang";

@Introspected
export class Book {
    title = "";
}

@Introspected
export class Catalog<V extends Book> {
    prices: number[] = [];
    items: V[] = [];
    index: Record<string, V> = {};

    constructor(public item: V) {
    }
}

@Introspected
export class Unbounded<W> {
    items: W[] = [];

    constructor(public item: W) {
    }
}

@Introspected
export class Fuzz<T extends Comparable<T>, V extends T[]> {
    constructor(public t: T, public v: V) {
    }
}
''')
        def properties = { String name -> getIntrospection(context, name).beanProperties.collectEntries { [it.name, it.asArgument()] } }
        def catalog = properties("app.Catalog")
        def unbounded = properties("app.Unbounded")
        def fuzz = properties("app.Fuzz")

        expect:
        catalog.collectEntries { name, argument -> [name, render(argument)] } == [prices: "List<Double>", items: "List<V extends Book>", index: "Map<String, V extends Book>", item: "V extends Book"]
        catalog.items.typeParameters[0].equalsStructure(catalog.item)
        catalog.index.typeParameters[1].equalsStructure(catalog.item)
        !catalog.items.equalsStructure(unbounded.items)
        !catalog.item.equalsStructure(unbounded.item)
        catalog.item.arrayType().componentType().equalsStructure(catalog.item)

        and: "a variable that is met through the bound of another names itself in its bound"
        render(fuzz.t) == "T extends Comparable<T extends Comparable>"
        ((GenericPlaceholder<?>) fuzz.v).bounds*.type == [List]
        render(((GenericPlaceholder<?>) fuzz.v).bounds[0].typeParameters[0]) == "T extends Comparable<T extends Comparable>"

        cleanup:
        context.close()
    }

    void "the bounds of a variable are kept wherever Java has it"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Bean", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";

export interface Payment {
    pay(): void;
}

export interface Event<T> {
    of(value: T): void;
}

@Singleton
export class Bean<S extends Payment, U, P extends string[]> {
    @Inject field!: Event<S>;

    constructor(one: Event<S>, none: Event<U>, parameterizedBound: Event<P>, concrete: Event<Payment>, direct: S, nested: Event<S[]>) {
    }

    @Inject
    inject(injected: Event<S>): void {
    }

    @Executable
    observe<M extends Payment>(event: Event<M>, variable: M): void {
    }

    @Executable
    returns(): Event<S> | null {
        return null;
    }
}
''')
        def arguments = byName(definition.constructor.arguments)
        def observe = method(definition, "observe")

        expect:
        arguments.collectEntries { name, argument -> [name, render(argument)] } == [
            one: "Event<S extends Payment>", none: "Event<U extends Object>", parameterizedBound: "Event<P extends List<String>>", concrete: "Event<Payment>",
            direct: "S extends Payment", nested: "Event<List<S extends Payment>>"]
        bounds(definition.injectedFields.find { it.name == "field" }.asArgument().typeParameters[0]) == ["app.Payment"]
        bounds(definition.injectedMethods.find { it.name == "inject" }.arguments[0].typeParameters[0]) == ["app.Payment"]
        bounds(observe.event.typeParameters[0]) == ["app.Payment"]
        bounds(observe.variable) == ["app.Payment"]
        bounds(definition.executableMethods.find { it.methodName == "returns" }.returnType.asArgument().typeParameters[0]) == ["app.Payment"]

        and: "a variable that is renamed stands for the same variable"
        Argument<?> renamed = arguments.one.typeParameters[0].withName("other")
        renamed.name == "other"
        ((GenericPlaceholder<?>) renamed).variableName == "S"
        bounds(renamed) == ["app.Payment"]
    }

    @PendingFeature(reason = "Java is given the first bound of an intersection")
    void "a variable with several bounds keeps them all"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Bean", '''
import { Singleton } from "java:jakarta.inject";

export interface Payment {
    pay(): void;
}

export interface Refundable {
    refund(): void;
}

@Singleton
export class Bean<T extends Payment & Refundable> {
    constructor(several: T[]) {
    }
}
''')

        expect:
        bounds(definition.constructor.arguments[0].typeParameters[0]) == ["app.Payment", "app.Refundable"]
    }

    void "a method observes the variable of its class, and what a subclass puts in its place"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export interface Event<T> {
    of(value: T): void;
}

export class User {
}

@Singleton
export class Base<X extends number> {
    @Executable
    observe(event: Event<X>, direct: X, nested: Event<X[]>): void {
    }
}

@Singleton
export class Sub extends Base<int> {
}

export class Dao<T> {
}

@Singleton
export class UserDao extends Dao<User> {
}

export class DaoClient<T> {
    @Inject
    dao!: Dao<T>;
}

@Singleton
export class UserDaoClient extends DaoClient<User> {
}

export class GenericController<T> {
    @Post
    save(@Body entity: T): T {
        return entity;
    }
}

@Controller
export class StatusController extends GenericController<string> {
}
''')
        def observed = { String name -> method(definitions[name], "observe").collectEntries { argument, value -> [argument, render(value)] } }

        expect:
        observed('$Base$Definition') == [event: "Event<X extends Number>", direct: "X extends Number", nested: "Event<List<X extends Number>>"]
        observed('$Sub$Definition') == [event: "Event<Integer>", direct: "Integer", nested: "Event<List<Integer>>"]

        and: "an inherited field and an inherited method"
        definitions['$UserDaoClient$Definition'].injectedFields.first().asArgument().typeParameters*.type*.name == ["app.User"]
        definitions['$StatusController$Definition'].executableMethods[0].argumentTypes == [String] as Class[]
        definitions['$StatusController$Definition'].executableMethods[0].returnType.type == String
    }

    void "what a generic superclass declares is called, injected and advised in the class that says what its variables are"() {
        given:
        ApplicationContext context = buildContext('''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { annotation } from "micronaut";

export const Exclaimed = annotation(Around);

@Singleton
@InterceptorBean(Exclaimed)
export class ExclaimedInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed() + "!";
    }
}

@Singleton
export class Engine {
    start(): string {
        return "started";
    }
}

export abstract class Base<T, V> {
    @Inject injected!: T;
    protected given: T | null = null;

    @Inject
    give(given: T): void {
        this.given = given;
    }

    @Executable
    save(value: V): V {
        return value;
    }
}

@Singleton
export class Sub extends Base<Engine, int> {
    read(): string {
        return `${this.injected.start()} ${this.injected === this.given}`;
    }
}

@Singleton
@Exclaimed
export class Advised extends Base<Engine, string> {
}

@Introspected
export class Page<T> {
    title: T | null = null;
}

@Introspected
export class Names extends Page<string> {
}
''')
        def sub = getBean(context, "app.Sub")
        def definition = getBeanDefinition(context, "app.Sub")
        def title = getIntrospection(context, "app.Names").getRequiredProperty("title", String)
        def names = context.classLoader.loadClass("app.Names").newInstance()

        when:
        title.set(names, "Dune")

        then:
        definition.executableMethods.find { it.methodName == "save" }.invoke(sub, 3) == 3
        sub.injected.start() == "started"
        sub.read() == "started true"
        getBean(context, "app.Advised").save("a") == "a!"
        title.get(names) == "Dune"

        cleanup:
        context.close()
    }

    void "an alias at an injection point is the type it names, with its type arguments"() {
        given:
        ApplicationContext context = buildContext([
            "app/types.ts" : '''
export interface Repository<T> {
    name(): string;
    save(value: T): void;
}

export type Of<T> = Repository<T>;

export type Maybe<T> = Repository<T> | null;

export type Lists<T> = Repository<T>[];
''',
            "app/source.ts": '''
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import type { Lists, Maybe, Of, Repository } from "./types";

@Singleton
export class Strings implements Repository<string> {
    name(): string {
        return "strings";
    }

    save(value: string): void {
    }
}

@Singleton
export class Integers implements Repository<int> {
    name(): string {
        return "integers";
    }

    save(value: int): void {
    }
}

@Singleton
export class Holder {
    @Inject
    private integers!: Of<int>;

    constructor(private readonly strings: Of<string>, private readonly booleans: Maybe<boolean>, private readonly all: Lists<string>) {
    }

    names(): string {
        return `${this.strings.name()} ${this.integers.name()} ${this.booleans} ${this.all.map(each => each.name())}`;
    }
}
'''])
        def arguments = byName(getBeanDefinition(context, "app.Holder").constructor.arguments)

        expect:
        arguments.collectEntries { name, argument -> [name, render(argument)] } == [strings: "Repository<String>", booleans: "Repository<Boolean>", all: "List<Repository<String>>"]
        arguments.booleans.isNullable()
        getBean(context, "app.Holder").names() == "strings integers null strings"

        cleanup:
        context.close()
    }

    void "a bean is injected as a module exports it again, under another name or with all of another module"() {
        given:
        ApplicationContext context = buildContext([
            "app/engines/engine.ts": '''
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Fast = annotation(Qualifier);

export interface Engine<T> {
    start(): T;
}

@Singleton
@Fast
export class V8 implements Engine<string> {
    start(): string {
        return "V8";
    }
}

export default class Wheel {
    turn(): string {
        return "turned";
    }
}
''',
            "app/index.ts"         : '''
export { V8 as Motor, Fast as Quick } from "./engines/engine";
export type { Engine } from "./engines/engine";
export { default as Wheel } from "./engines/engine";
export * from "./engines/engine";
export * as engines from "./engines/engine";
''',
            "app/source.ts"        : '''
import { Factory } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { engines, Motor, Quick, Wheel } from "./index";
import type { Engine, V8 } from "./index";

@Factory
export class Wheels {
    @Singleton
    wheel(): Wheel {
        return new Wheel();
    }
}

@Singleton
export class Car {
    @Inject
    @Quick
    private quick!: Engine<string>;

    constructor(private readonly motor: Motor, private readonly v8: V8, private readonly named: engines.V8, private readonly wheel: Wheel) {
    }

    describe(): string {
        return `${this.motor.start()} ${this.motor === this.v8} ${this.v8 === this.named} ${this.quick === this.motor} ${this.wheel.turn()} ${this.motor instanceof engines.V8}`;
    }
}
'''])

        expect:
        getBean(context, "app.Car").describe() == "V8 true true true turned true"
        getBeanDefinition(context, "app.Car").constructor.arguments*.type*.name == ["app.engines.V8", "app.engines.V8", "app.engines.V8", "app.engines.Wheel"]

        cleanup:
        context.close()
    }
}
