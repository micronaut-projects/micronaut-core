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
import io.micronaut.core.type.Argument
import io.micronaut.core.type.GenericPlaceholder
import io.micronaut.inject.BeanDefinition
import spock.lang.PendingFeature

import java.util.function.Function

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

    private static List<String> variableNames(List<Argument<?>> arguments) {
        return arguments.collect { it instanceof GenericPlaceholder ? it.variableName : null }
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

    void "the type arguments of a supertype: #description"() {
        given:
        BeanDefinition<?> definition = buildBeanDefinition("app", "Test", '''
import { Singleton } from "java:jakarta.inject";
import { Function, Supplier } from "java:java.util.function";
import { Comparable } from "java:java.lang";
import type { int, long } from "micronaut";

''' + source)

        expect:
        expected.every { String name, List<Class<?>> types -> definition.getTypeArguments(name)*.type == types }
        definition.getTypeArguments(Function)*.name == (expected.containsKey(Function.name) ? ["T", "R"] : [])

        where:
        description                      | expected                                                                                  | source
        "an inherited interface"         | [(Function.name): [String, Integer]]                                                      | '''
export interface Foo extends Function.Required<string, int> {
}

@Singleton
export class Test implements Foo {
    apply(value: string): int {
        return 10;
    }
}
'''
        "through two interfaces"         | [(Function.name): [String, Integer], "app.Foo": [Integer]]                                | '''
export interface Foo<T> extends Function.Required<string, T> {
}

export interface Bar extends Foo<int> {
}

@Singleton
export class Test implements Bar {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a superclass that implements"   | [(Function.name): [String, Integer]]                                                      | '''
export abstract class Foo implements Function.Required<string, int> {
    abstract apply(value: string): int;
}

@Singleton
export class Test extends Foo {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a superclass"                   | ["app.Foo": [String, Integer]]                                                            | '''
export abstract class Foo<T, R> {
    abstract apply(value: T): R;
}

@Singleton
export class Test extends Foo<string, int> {
    apply(value: string): int {
        return 10;
    }
}
'''
        "a chain"                        | ["app.ChainB": [Boolean], "app.ChainC": [Boolean, Double, Integer], "app.ChainD": [Boolean, Double, String, Integer], "app.ChainE": [Boolean, Double, String, Long]] | '''
export interface ChainE<A, B, C, D> {
    e(a: A, b: B, c: C, d: D): void;
}

export interface ChainD<A, B, C, E> extends ChainE<A, B, C, long> {
    d(e: E): void;
}

export abstract class ChainC<A, B, E> implements ChainD<A, B, string, E> {
    e(a: A, b: B, c: string, d: long): void {
    }

    d(e: E): void {
    }
}

export class ChainB<A> extends ChainC<A, number, int> {
}

@Singleton
export class Test extends ChainB<boolean> {
}
'''
        "an exception handler"           | ["app.Handler": [IllegalStateException, Supplier_]]                                       | '''
import { IllegalStateException } from "java:java.lang";

export interface Handler<T extends Error, R> {
    handle(request: string, exception: T): R | null;
}

@Singleton
export class Test implements Handler<IllegalStateException, Supplier<string>> {
    handle(request: string, exception: IllegalStateException): Supplier<string> | null {
        return null;
    }
}
'''
    }

    private static final Class<?> Supplier_ = java.util.function.Supplier

    void "the keys of the type arguments name the whole hierarchy, also of a class that is advised"() {
        given:
        String source = '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Singleton } from "java:jakarta.inject";
import type { int, long } from "micronaut";
import { annotation } from "micronaut";

export const Mutating = annotation(Around);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

export interface Repo<T> {
    find(id: T): void;
}

export interface Marker {
    mark(): void;
}

export abstract class Base<X> implements Marker {
    mark(): void {
    }

    of(value: X): void {
    }
}

@Singleton
export class BothRepo extends Base<long> implements Repo<string> {
    find(id: string): void {
    }
}

export abstract class NumberRepo<X extends number> implements Repo<X> {
    find(id: X): void {
    }
}

@Singleton
export class IntRepo extends NumberRepo<int> {
}

@Singleton
export class ProxiedRepo implements Repo<int> {
    find(id: int): void {
    }

    @Mutating
    hello(name: string): string {
        return name;
    }
}

export class UserRepo<T> {
    repo(): Repo<T> | null {
        return null;
    }
}

@Singleton
@Mutating
export class ProxiedUserRepo extends UserRepo<string> {
    hello(): string {
        return "hello";
    }
}
'''
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", source)
        // what is written for the Java type of every class holds the JavaScript object
        def keys = { BeanDefinition<?> definition -> definition.typeArgumentKeys.findAll { !it.startsWith("io.micronaut.context.typescript.") }.collect { it.substring(it.lastIndexOf('.') + 1) } as Set }
        def both = definitions['$BothRepo$Definition']
        def intRepo = definitions['$IntRepo$Definition']
        def proxied = definitions.find { it.key.startsWith('$ProxiedRepo$Definition$Intercepted') }.value

        expect:
        keys(both) == ["BothRepo", "Base", "Marker", "Repo"] as Set
        both.getTypeArguments("app.Repo")*.type == [String]
        both.getTypeArguments("app.Base")*.type == [Long]
        both.getTypeArguments("app.Marker").isEmpty()
        both.getTypeArguments("app.BothRepo").isEmpty()
        both.typeArgumentKeys.every { both.getTypeArguments(both.beanType.classLoader.loadClass(it)) == both.getTypeArguments(it) }

        and: "an argument bound at an intermediate type"
        keys(intRepo) == ["IntRepo", "NumberRepo", "Repo"] as Set
        intRepo.getTypeArguments("app.Repo")*.type == [Integer]
        intRepo.getTypeArguments("app.NumberRepo")*.type == [Integer]

        and: "the definition of the type advice is put in answers for the type itself"
        keys(proxied) == ["ProxiedRepo", "Repo"] as Set
        proxied.getTypeArguments("app.Repo")*.type == [Integer]
        definitions.find { it.key.startsWith('$ProxiedUserRepo$Definition$Intercepted') }.value.getTypeArguments("app.UserRepo")*.type == [String]
    }

    void "an introspection answers the type arguments of what a data class implements, as its definition does"() {
        given:
        java('''
package beside;

public interface Container<E, F> {
}
''', '''
package beside;

public interface Flipped<F, E> extends Container<E, F> {
}
''', '''
package beside;

public interface Strings extends Iterable<String> {
}
''')
        String source = '''
import { Flipped, Strings } from "java:beside";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { Iterator } from "java:java.util";
import type { JavaIterable, int } from "micronaut";

export interface Validator<A, T> {
    isValid(value: T): boolean;
    describe(value: A): string;
}

@Introspected
@Singleton
export class Bound implements Validator<string, int> {
    isValid(value: int): boolean {
        return true;
    }

    describe(value: string): string {
        return value;
    }
}

@Introspected
@Singleton
export class Open<T> implements Validator<string, T> {
    isValid(value: T): boolean {
        return true;
    }

    describe(value: string): string {
        return value;
    }
}

@Introspected
@Singleton
export class Holder<X, Y> implements Flipped<X, Y> {
}

@Introspected
export class Table<K, V> {
}

@Introspected
@Singleton
export class Swapped<K, V> extends Table<V, K> {
}

@Introspected
@Singleton
export class Nested<X> extends Table<string, X[]> {
}

@Introspected
@Singleton
export class Plain {
}
'''
        ApplicationContext context = buildContext(source)
        def introspection = { String name -> getIntrospection(context, "app." + name) }
        def definition = { String name -> getBeanDefinition(context, "app." + name) }

        expect:
        introspection("Bound").getTypeArguments("app.Validator")*.type == [String, Integer]
        introspection("Bound").getTypeArguments("app.Validator")*.name == ["A", "T"]
        introspection("Bound").getTypeArguments(Comparable) == []
        introspection("Bound").getTypeArguments("does.not.Exist") == []

        and: "an argument that is left open is the variable"
        introspection("Open").getTypeArguments("app.Validator")*.type == [String, Object]
        introspection("Open").getTypeArguments("app.Validator")[1].isTypeVariable()
        introspection("Open").getTypeArguments()*.name == ["T"]

        and: "in the variables of the class, by their position"
        variableNames(introspection("Holder").getTypeArguments("beside.Flipped")) == ["X", "Y"]
        introspection("Holder").getTypeArguments("beside.Container")*.name == ["E", "F"]
        variableNames(introspection("Holder").getTypeArguments("beside.Container")) == ["Y", "X"]
        variableNames(introspection("Swapped").getTypeArguments("app.Table")) == ["V", "K"]
        introspection("Nested").getTypeArguments("app.Table")*.type == [String, List]
        variableNames(introspection("Nested").getTypeArguments("app.Table")[1].typeParameters as List) == ["X"]

        and: "and the same as the definition"
        ["Bound": "app.Validator", "Open": "app.Validator", "Holder": "beside.Container", "Swapped": "app.Table", "Nested": "app.Table"].every { String name, String supertype ->
            introspection(name).getTypeArguments(supertype) == definition(name).getTypeArguments(supertype)
        }

        and: "nothing where nothing is bound"
        introspection("Plain").getTypeArguments() == []
        introspection("Plain").getTypeArguments("app.Validator") == []
        introspection("Plain").getTypeArguments((Class) null) == []
        introspection("Plain").getTypeArguments((String) null) == []

        cleanup:
        context.close()
    }

    void "an executable method is described with the type it returns: #returned"() {
        expect:
        buildBeanDefinition("app", "Test", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Singleton
export class Test {
    @Executable
    test(): RETURNED {
        throw new Error();
    }
}
'''.replace("RETURNED", returned)).getRequiredMethod("test").getDescription(true).startsWith(described)

        where:
        returned                   | described
        "Map<string, int>[]"       | "List<Map<String, Integer>>"
        "string[][]"               | "List<List<String>>"
        "string[]"                 | "List<String>"
        "Record<string, int>"      | "Map<String, Integer>"
        "Map<string, Set<string>>" | "Map<String, Set<String>>"
    }

    void "the type arguments of what a factory makes, also where its method is advised"() {
        given:
        Map<String, BeanDefinition> definitions = buildBeanDefinitions("app", '''
import { Around, InterceptorBean } from "java:io.micronaut.aop";
import type { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { BeanCreatedEventListener } from "java:io.micronaut.context.event";
import type { BeanCreatedEvent } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { Function } from "java:java.util.function";
import type { int } from "micronaut";
import { annotation } from "micronaut";

export const Mutating = annotation(Around);

@Singleton
@InterceptorBean(Mutating)
export class MutatingInterceptor implements MethodInterceptor.Required<any, any> {
    intercept(context: MethodInvocationContext<any, any>): any {
        return context.proceed();
    }
}

export interface Foo extends Function.Required<string, int> {
}

export class Ten implements Foo {
    apply(value: string): int {
        return 10;
    }
}

export class Listener implements BeanCreatedEventListener.Required<Ten> {
    onCreated(event: BeanCreatedEvent<Ten>): Ten {
        return event.getBean();
    }
}

@Factory
export class Functions {
    @Bean
    plain(): Function.Required<string, int> {
        return new Ten();
    }

    @Bean
    inherited(): Foo {
        return new Ten();
    }

    @Bean
    @Mutating
    advised(): Function.Required<string, int> {
        return new Ten();
    }

    @Bean
    listener(): BeanCreatedEventListener.Required<Ten> {
        return new Listener();
    }
}
''')
        def of = { String method -> definitions.findAll { it.key.contains('$Functions$' + method) }.values() }

        expect:
        ["Plain", "Inherited", "Advised"].every { String method ->
            !of(method).isEmpty() && of(method).every { it.getTypeArguments(Function)*.type == [String, Integer] && it.getTypeArguments(Function)*.name == ["T", "R"] }
        }
        of("Listener").every { it.getTypeArguments(io.micronaut.context.event.BeanCreatedEventListener)*.type*.name == ["app.Ten"] }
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
