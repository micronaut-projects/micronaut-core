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
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PropertyElement
import org.jspecify.annotations.NonNull
import spock.lang.PendingFeature

import java.util.function.Supplier

/**
 * The generics of a TypeScript source as elements: the counterpart of what the Java {@code ClassElementSpec} says of
 * them.
 */
class GenericElementSpec extends AbstractTypeScriptTypeElementSpec {

    void "the members of a class that binds the variables of the classes it extends have the types it names"() {
        expect:
        buildClassElement("app", '''
import { AbstractCollection } from "java:java.util";
import type { Iterator } from "java:java.util";
import type { int } from "micronaut";

export interface One<E> {
    one(value: E): void;
}

export interface Text {
    text(): string;
}

export class Label implements Text {
    text(): string {
        return "label";
    }
}

export abstract class Parent<T extends Text> extends AbstractCollection<T> {
    abstract size(): int;
    abstract iterator(): Iterator<T>;

    parentFunc(name: T): T {
        return name;
    }

    all(): T[] {
        return [];
    }
}

export abstract class Test extends Parent<Label> implements One<string> {
    one(value: string): void {
    }
}
''', "Test") { ClassElement test ->
            Map<String, MethodElement> methods = test.getEnclosedElements(ElementQuery.ALL_METHODS).collectEntries { [it.name, it] }
            assert methods.add.parameters[0].genericType.simpleName == "Label"
            assert methods.iterator.genericReturnType.firstTypeArgument.get().simpleName == "Label"
            assert methods.stream.genericReturnType.firstTypeArgument.get().simpleName == "Label"
            assert methods.parentFunc.genericReturnType.simpleName == "Label"
            assert methods.parentFunc.parameters[0].genericType.simpleName == "Label"
            assert methods.all.genericReturnType.firstTypeArgument.get().simpleName == "Label"
            assert methods.one.parameters[0].type.name == "java.lang.String"
            assert test.getTypeArguments("app.One").E.name == "java.lang.String"
            assert test.getTypeArguments("app.Parent").T.name == "app.Label"
            assert test.getTypeArguments(Collection).E.name == "app.Label"
            assert test.getTypeArguments(Iterable).T.name == "app.Label"
            assert test.superType.get().typeArguments.T.name == "app.Label"
            assert test.superType.get().name == "app.Parent"
            true
        }
    }

    void "a type variable of a class or of a method is a placeholder that its declaration is found from"() {
        expect:
        buildClassElement("app", '''
import { Controller, Get } from "java:io.micronaut.http.annotation";

export class Foo {
}

@Controller("/test")
export class Test<T extends Foo, S> {
    constructor(readonly items: T[]) {
    }

    @Get("/one")
    one(argument: T): T {
        return argument;
    }

    array(argument: T[]): T[] {
        return argument;
    }

    set(argument: Set<T>): Map<string, T> {
        return new Map();
    }

    method<M extends Foo>(argument: M): M[] {
        return [argument];
    }

    bounded<N extends T>(argument: N[]): N[] {
        return argument;
    }

    open(argument: S): S {
        return argument;
    }
}
''', "Test") { ClassElement test ->
            def method = { String name -> test.findMethod(name).get() }
            assert test.declaredGenericPlaceholders*.variableName == ["T", "S"]
            assert test.declaredGenericPlaceholders.every { it.declaringElement.get() == test }
            assert test.typeArguments.keySet() as List == ["T", "S"]

            assert method("one").returnType.name == "app.Foo"
            assert method("one").parameters[0].type.name == "app.Foo"
            assert method("one").genericReturnType instanceof GenericPlaceholderElement
            assert method("one").genericReturnType.isGenericPlaceholder()
            assert method("one").genericReturnType.isTypeVariable()
            assert !method("one").genericReturnType.isWildcard()
            assert !method("one").genericReturnType.isRawType()
            assert method("one").genericReturnType.variableName == "T"
            assert method("one").genericReturnType.declaringElement.get() == test

            // an array is a list to Java, in which the variable is a placeholder too
            assert method("array").returnType.name == "java.util.List"
            assert method("array").returnType.typeArguments.E.name == "app.Foo"
            assert method("array").returnType.typeArguments.E.isGenericPlaceholder()
            assert method("array").parameters[0].type.typeArguments.E.variableName == "T"
            assert method("set").parameters[0].type.name == "java.util.Set"
            assert method("set").parameters[0].type.typeArguments.E.name == "app.Foo"
            assert method("set").returnType.typeArguments.V.name == "app.Foo"
            assert method("set").returnType.typeArguments.K.name == "java.lang.String"
            assert !method("set").returnType.typeArguments.K.isGenericPlaceholder()

            assert method("method").declaredTypeVariables*.variableName == ["M"]
            assert method("method").declaredTypeVariables[0].declaringElement.get() == method("method")
            assert method("method").declaredTypeArguments.M.name == "app.Foo"
            assert method("method").parameters[0].type.name == "app.Foo"
            assert method("method").genericReturnType.typeArguments.E.variableName == "M"
            assert method("method").genericReturnType.typeArguments.E.declaringElement.get() == method("method")
            assert method("one").declaredTypeVariables.empty

            assert method("bounded").declaredTypeVariables[0].bounds*.name == ["app.Foo"]
            assert method("bounded").parameters[0].type.typeArguments.E.name == "app.Foo"
            assert method("open").returnType.name == "java.lang.Object"
            assert test.primaryConstructor.get().parameters[0].genericType.typeArguments.E.variableName == "T"
            true
        }
    }

    void "a type of Java that a class implements has the type arguments the class gives it"() {
        expect:
        buildClassElement("app", '''
import type { HttpResponse } from "java:io.micronaut.http";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Controller, Get } from "java:io.micronaut.http.annotation";
import type { Supplier } from "java:java.util.function";
import type { long } from "micronaut";

export interface GenericRepository<E, I> {
    find(id: I): E | null;
}

export interface Repo<E, I> extends GenericRepository<E, I> {
    save(entity: E): void;
}

@Introspected
export class BaseResponse<T> {
    body: T | null = null;
}

@Introspected
export class ResponseObject<T> extends BaseResponse<T> {
    name = "";
}

@Introspected
export class Dto {
    locale = "";
}

export abstract class MyRepo implements Repo<Dto, long> {
    abstract find(id: long): Dto | null;
    abstract save(entity: Dto): void;
}

@Controller("/test")
export class TestController implements Supplier<string> {
    get(): string {
        return "";
    }

    @Get
    endpoint(): HttpResponse<ResponseObject<Dto[]>> {
        throw new Error();
    }

    repo(): MyRepo {
        throw new Error();
    }
}
''', "TestController") { ClassElement controller ->
            assert controller.getTypeArguments(Supplier).T.name == "java.lang.String"
            ClassElement response = controller.findMethod("endpoint").get().returnType
            assert response.name == "io.micronaut.http.HttpResponse"
            assert response.typeArguments.size() == 1
            ClassElement body = response.firstTypeArgument.get()
            assert body.name == "app.ResponseObject"
            assert body.fields*.name as Set == ["name", "body"] as Set
            def field = body.fields.find { it.name == "body" }
            assert field.genericType.name == "java.util.List"
            assert field.genericType.firstTypeArgument.get().name == "app.Dto"
            assert field.genericType.firstTypeArgument.get().fields*.name == ["locale"]
            def repo = controller.findMethod("repo").get().returnType
            assert repo.getTypeArguments("app.Repo").E.simpleName == "Dto"
            assert repo.getTypeArguments("app.Repo").I.name == "java.lang.Long"
            assert repo.getTypeArguments("app.GenericRepository").E.simpleName == "Dto"
            assert repo.getTypeArguments("app.GenericRepository").E.beanProperties*.name == ["locale"]
            true
        }
    }

    void "a type variable that its own bound names comes to an end"() {
        expect:
        buildClassElement("app", '''
import type { Comparable } from "java:java.lang";

export interface MyBuilder<T extends MyBuilder<any>> {
    build(): T;
}

export class MyBean<T extends MyBuilder<any>> {
    own(): MyBuilder<T> {
        throw new Error();
    }

    any(): MyBuilder<any> {
        throw new Error();
    }
}

export class Sorted<T extends Comparable<T>> {
    item(): T {
        throw new Error();
    }
}

export class Test<T extends Test<T>> {
    self(): T {
        throw new Error();
    }
}

export class Factory {
    bean(): MyBean<any> {
        return new MyBean();
    }

    sorted(): Sorted<any> {
        return new Sorted();
    }

    test(): Test<any> {
        return new Test();
    }
}
''', "Factory") { ClassElement factory ->
            def types = { String name -> factory.findMethod(name).get().returnType }
            ClassElement sorted = types("sorted")
            assert sorted.declaredGenericPlaceholders[0].name == "java.lang.Comparable"
            assert sorted.declaredGenericPlaceholders[0].typeArguments.T.name == "java.lang.Comparable"
            ClassElement test = types("test")
            assert test.declaredGenericPlaceholders[0].name == "app.Test"
            assert test.declaredGenericPlaceholders[0].typeArguments.T.name == "app.Test"
            assert types("bean").declaredGenericPlaceholders[0].name == "app.MyBuilder"
            def own = types("bean").findMethod("own").get().returnType
            assert own.name == "app.MyBuilder"
            assert own.typeArguments.keySet() as List == ["T"]
            true
        }
    }

    void "a class without type arguments has those of the bounds of its variables, and a nested type has its own"() {
        expect:
        buildClassElement("app", '''
export class Test {
    method1(): string[][][] {
        return [];
    }

    method2(): Map<string, Set<string>[]> {
        return new Map();
    }
}
''', "Test") { ClassElement test ->
            ClassElement type = test.findMethod("method1").get().genericReturnType
            3.times {
                assert type.name == "java.util.List"
                type = type.typeArguments.E
                assert !type.isGenericPlaceholder()
                assert !type.isWildcard()
                assert !type.isRawType()
            }
            assert type.name == "java.lang.String"
            ClassElement map = test.findMethod("method2").get().genericReturnType
            assert map.allTypeArguments.get("java.util.Map").V.name == "java.util.List"
            assert map.typeArguments.V.typeArguments.E.typeArguments.E.name == "java.lang.String"
            true
        }
    }

    void "two uses of a type are equal whatever they are used with"() {
        expect:
        buildClassElement("app", '''
import type { BigDecimal } from "java:java.math";

export class Test<T extends BigDecimal> {
    number(): BigDecimal {
        throw new Error();
    }

    list(): BigDecimal[] {
        return [];
    }

    maybe(): BigDecimal | null {
        return null;
    }

    self(): Test<T> {
        return this;
    }

    other(): Test<BigDecimal> | null {
        return null;
    }
}
''', "Test") { ClassElement test ->
            ClassElement number = test.findMethod("number").get().returnType
            assert test.findMethod("list").get().returnType.typeArguments.E == number
            assert test.findMethod("maybe").get().returnType == number
            assert test.findMethod("self").get().returnType == test
            assert test.findMethod("other").get().returnType == test
            assert test.findMethod("other").get().returnType.typeArguments.T == number
            true
        }
    }

    void "Java calls a member that a class inherits with the types the class that declares it has"() {
        given: "an inherited method, field and constructor, whose types are variables where they are declared"
        ApplicationContext context = buildContext('''
import { Executable } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";

@Singleton
export class Service implements Named {
    name(): string {
        return "service";
    }
}

export interface Named {
    name(): string;
}

export class Base<T, S extends Named> {
    @Inject
    field!: S;
    injected = "";

    constructor(private readonly given: S) {
    }

    @Inject
    setInjected(service: S): void {
        this.injected = service.name();
    }

    @Executable
    echo(value: T): T {
        return value;
    }

    @Executable
    names(): string {
        return [this.given.name(), this.field.name(), this.injected].join(",");
    }
}

@Singleton
export class Sub extends Base<string, Service> {
}
''')
        BeanDefinition definition = getBeanDefinition(context, "app.Sub")
        def bean = getBean(context, "app.Sub")

        expect:
        definition.constructor.arguments*.type*.name == ["app.Service"]
        definition.getRequiredMethod("echo", String).arguments[0].type == String
        definition.getRequiredMethod("echo", String).invoke(bean, "x") == "x"
        definition.getRequiredMethod("names").invoke(bean) == "service,service,service"
        bean.echo("y") == "y"

        cleanup:
        context.close()
    }

    @PendingFeature(reason = "JavaSignatures of the polyglot module follows the bounds of two classes that name each other without end: StackOverflowError")
    void "two classes whose type variables name each other"() {
        expect:
        buildClassElement("app", '''
export class First<T extends Second<any>> {
    second(): T | null {
        return null;
    }
}

export class Second<T extends First<any>> {
    first(): T | null {
        return null;
    }
}
''', "First") { ClassElement first -> first.findMethod("second").get().returnType.name } == "app.Second"
    }

    void "the members of a Java type of a package marked as not null have the TypeScript types it is used with"() {
        expect:
        buildClassElement("app", '''
import type { Page } from "java:io.micronaut.typescript.annotation.processing.test.fixture.nullmarked";

export enum Genre {
    Novel, Poetry
}

export class Book {
    constructor(readonly title: string) {
    }
}

export class Catalog {
    books(): Page<Book> {
        throw new Error("not called");
    }

    genres(): Page<Genre> {
        throw new Error("not called");
    }

    first(): Book | null {
        return null;
    }
}
''', "Catalog") { ClassElement catalog ->
            [books: "app.Book", genres: "app.Genre"].each { method, name ->
                ClassElement page = catalog.findMethod(method).get().genericReturnType
                ClassElement entry = page.beanProperties.find { it.name == "entries" }.genericType.firstTypeArgument.get()
                Map<String, PropertyElement> properties = entry.beanProperties.collectEntries { [it.name, it] }
                Map<String, FieldElement> fields = entry.fields.collectEntries { [it.name, it] }

                assert properties.node.genericType.name == name
                assert properties.node.nonNull
                assert properties.previous.genericType.name == name
                assert properties.previous.nullable
                assert properties.others.genericType.name == name
                assert properties.others.genericType.array
                assert properties.cursor.genericType.nonNull
                assert fields.node.genericType.name == name
                assert fields.node.nonNull
                assert fields.others.genericType.array
                // nothing is put on the class where it is used
                assert !catalog.findMethod(method).get().genericReturnType.firstTypeArgument.get().hasAnnotation(NonNull)
            }
            assert catalog.findMethod("first").get().returnType.nullable
            true
        }
    }
}
