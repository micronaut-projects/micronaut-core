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

import io.micronaut.core.annotation.Introspected
import io.micronaut.http.HttpMethod
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ConstructorElement
import io.micronaut.inject.ast.ElementModifier
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement
import io.micronaut.inject.ast.MethodElement
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank

/**
 * The elements of the types of a source: their members, their modifiers, what they inherit and what a query finds.
 */
class SourceElementSpec extends AbstractElementInspectionSpec {

    void "a class has the name of its package and the annotations it is marked with"() {
        expect:
        inspect('''
import { Executable } from "java:io.micronaut.context.annotation";
import { SingleResult } from "java:io.micronaut.core.async.annotation";
import { StringUtils } from "java:io.micronaut.core.util";
import { Named, Singleton } from "java:jakarta.inject";

@Singleton
@Named(StringUtils.TRUE)
export class Service {
    @SingleResult
    @Executable
    stream(): object {
        return {};
    }
}
''') { type ->
            ClassElement service = type("Service")
            assert service.name == "app.Service"
            assert service.canonicalName == "app.Service"
            assert service.simpleName == "Service"
            assert service.package.name == "app"
            assert service.package.simpleName == "app"
            assert service.hasAnnotation("jakarta.inject.Singleton")
            assert service.hasStereotype("jakarta.inject.Scope")
            assert !service.hasAnnotation("jakarta.inject.Scope")
            assert service.stringValue("jakarta.inject.Named").get() == "true"
            assert service.methods.find { it.name == "stream" }.hasAnnotation("io.micronaut.core.async.annotation.SingleResult")
        }
    }

    void "the constructor a class is created with"() {
        expect:
        inspect('''
import { Creator, Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

export class Plain {
    run(): string {
        return "run";
    }
}

export class Dependency {
}

export class Constructed {
    constructor(readonly dependency: Dependency) {
    }
}

@Introspected
export class Point {
    constructor(readonly x: int, readonly y: int = 0) {
    }
}

export class Parent {
    constructor(protected readonly name: string) {
    }
}

export class Child extends Parent {
    childMethod(): string {
        return this.name;
    }
}

export class EmptyParent {
    protected name = "";

    constructor() {
        this.name = "parent";
    }
}

export class EmptyChild extends EmptyParent {
}

export class Created {
    private name = "";

    @Creator
    static create(name: string): Created {
        const created = new Created();
        created.name = name;
        return created;
    }
}
''') { type ->
            def constructor = { String name -> (MethodElement) type(name).primaryConstructor.orElse(null) }
            def declared = { String name -> type(name).getEnclosedElements(ElementQuery.CONSTRUCTORS) }

            MethodElement plain = constructor("Plain")
            assert plain instanceof ConstructorElement
            assert plain.parameters.length == 0
            assert plain.isPublic()
            assert !plain.isPrivate()
            assert plain.modifiers == [ElementModifier.PUBLIC] as Set
            assert plain.declaringType.name == "app.Plain"
            assert plain.owningType.name == "app.Plain"
            assert type("Plain").defaultConstructor.get().parameters.length == 0
            assert !type("Plain").isInterface()

            MethodElement constructed = constructor("Constructed")
            assert constructed instanceof ConstructorElement
            assert constructed.parameters*.name == ["dependency"]
            assert constructed.parameters*.type*.name == ["app.Dependency"]
            assert constructed.modifiers == [ElementModifier.PUBLIC] as Set
            assert constructed.declaringType.name == "app.Constructed"
            assert declared("Constructed").size() == 1
            assert type("Constructed").defaultConstructor.isEmpty()

            assert constructor("Point") instanceof ConstructorElement
            assert constructor("Point").parameters*.name == ["x", "y"]
            assert constructor("Point").modifiers == [ElementModifier.PUBLIC] as Set
            assert type("Point").defaultConstructor.isEmpty()

            // a class without a constructor has that of the class it extends, as JavaScript gives it one
            assert constructor("Child") instanceof ConstructorElement
            assert constructor("Child").parameters*.name == ["name"]
            assert type("Child").defaultConstructor.isEmpty()
            assert constructor("EmptyChild").parameters.length == 0
            assert type("EmptyChild").defaultConstructor.get().parameters.length == 0

            MethodElement created = constructor("Created")
            assert !(created instanceof ConstructorElement)
            assert created.name == "create"
            assert created.isStatic()
            assert created.modifiers == [ElementModifier.PUBLIC, ElementModifier.STATIC] as Set
        }
    }

    void "the modifiers of classes, methods, fields and constants"() {
        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { ConversionService } from "java:io.micronaut.core.convert";

@Singleton
export class Service {
    @Inject
    private conversion!: ConversionService;

    static create(): Service {
        return new Service();
    }

    run(): string {
        return this.internal();
    }

    protected guarded(): string {
        return "guarded";
    }

    private internal(): string {
        return this.conversion.toString();
    }
}

export abstract class Shape {
    abstract area(): number;

    describe(): string {
        return "shape";
    }
}

@Introspected
export class Account {
    readonly owner: string = "";
    balance: number = 0;
}

export interface Contract {
    sign(): void;
}

export enum Color {
    RED = "red",
    GREEN = "green"
}
''') { type ->
            ClassElement service = type("Service")
            assert service.isPublic()
            assert !service.isAbstract()
            assert !service.isStatic()
            assert service.modifiers == [ElementModifier.PUBLIC] as Set
            Map<String, MethodElement> methods = service.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [it.name, it] }
            assert methods.run.isPublic()
            assert !methods.run.isStatic()
            assert methods.run.modifiers == [ElementModifier.PUBLIC] as Set
            assert methods.create.isStatic()
            assert methods.create.modifiers == [ElementModifier.PUBLIC, ElementModifier.STATIC] as Set
            // what a class keeps to itself is nothing Java calls, so there is no element for it; the other method is how injected fields reach the loops
            assert methods.keySet() - "micronautFieldsInjected" == ["run", "create"] as Set
            // the filter BeanElementBuilder.produceBeans and ElementQuery.onlyAccessible use
            def isPublic = ElementQuery.ALL_METHODS.onlyDeclared().modifiers { it.contains(ElementModifier.PUBLIC) }
            assert service.getEnclosedElements(isPublic)*.name as Set - "micronautFieldsInjected" == ["run", "create"] as Set
            // the Java field Micronaut injects is public, whatever the field of the class is
            assert service.fields*.name == ["conversion"]
            assert service.fields[0].modifiers == [ElementModifier.PUBLIC] as Set
            assert !service.fields[0].isFinal()

            ClassElement shape = type("Shape")
            assert shape.isAbstract()
            assert shape.modifiers == [ElementModifier.PUBLIC, ElementModifier.ABSTRACT] as Set
            methods = shape.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).collectEntries { [it.name, it] }
            assert methods.area.isAbstract()
            assert methods.area.modifiers == [ElementModifier.PUBLIC, ElementModifier.ABSTRACT] as Set
            assert methods.describe.modifiers == [ElementModifier.PUBLIC] as Set

            assert type("Contract").isInterface()
            assert type("Contract").findMethod("sign").get().isAbstract()

            def balance = type("Account").beanProperties.find { it.name == "balance" }
            assert balance.readMethod.get().modifiers == [ElementModifier.PUBLIC] as Set
            assert balance.writeMethod.get().modifiers == [ElementModifier.PUBLIC] as Set
            assert type("Account").beanProperties.find { it.name == "owner" }.writeMethod.isEmpty()

            assert type("Color").isEnum()
            def constants = ((EnumElement) type("Color")).elements()
            assert constants*.name == ["RED", "GREEN"]
            assert constants.every { it.modifiers == [ElementModifier.PUBLIC, ElementModifier.STATIC, ElementModifier.FINAL] as Set }
        }
    }

    void "an enum and a union of string literals are enum elements"() {
        expect:
        inspect('''
import { HttpMethod } from "java:io.micronaut.http";
import { Introspected } from "java:io.micronaut.core.annotation";

export enum Status {
    ACTIVE = "active",
    DISABLED = "disabled"
}

export type Mode = "fast" | "very-slow";

export class Route {
    handle(method: HttpMethod, mode: Mode): HttpMethod {
        return method;
    }

    all(methods: HttpMethod[], statuses: Status[]): void {
    }
}
''') { type ->
            ["Status": ["ACTIVE", "DISABLED"], "Mode": ["FAST", "VERY_SLOW"]].each { name, values ->
                def element = type(name)
                assert element instanceof EnumElement
                assert element.isEnum()
                assert element.values() == values
                assert element.elements()*.name == values
                assert element.elements().every { it.type.isEnum() && it.declaringType == element && it.owningType == element }
                assert element.beanProperties.every { !(it.name in values) }
            }
            def handle = type("Route").findMethod("handle").get()
            [handle.returnType, handle.parameters[0].type].each {
                assert it instanceof EnumElement
                assert it.values().containsAll(["GET", "POST"])
                assert it.name == HttpMethod.name
            }
            assert handle.parameters[1].type instanceof EnumElement
            type("Route").findMethod("all").get().parameters.each {
                def argument = it.genericType.firstTypeArgument.get()
                assert argument instanceof EnumElement
                assert argument.isEnum()
            }
        }
    }

    void "a query finds the methods, the constructors and the fields it asks for"() {
        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

export abstract class Parent {
    constructor(protected readonly name: string) {
    }

    parentMethod(): boolean {
        return true;
    }

    abstract inheritedAbstract(): boolean;
}

export abstract class Query extends Parent {
    constructor(name: string, protected readonly count: int) {
        super(name);
    }

    declaredMethod(): boolean {
        return true;
    }

    abstract declaredAbstract(): boolean;
}

@Introspected
export class Base {
    created: string = "today";
}

@Introspected
export class Contact extends Base {
    static VERSION: int = 1;

    @NotBlank
    name: string = "unknown";

    id: int = 0;
}
''') { type ->
            def named = { ElementQuery query -> type("Query").getEnclosedElements(query)*.name as Set }
            assert named(ElementQuery.ALL_METHODS) == ["declaredMethod", "declaredAbstract", "parentMethod", "inheritedAbstract"] as Set
            assert named(ElementQuery.ALL_METHODS.onlyDeclared()) == ["declaredMethod", "declaredAbstract"] as Set
            assert named(ElementQuery.ALL_METHODS.onlyAbstract()) == ["declaredAbstract", "inheritedAbstract"] as Set
            assert named(ElementQuery.ALL_METHODS.onlyConcrete()) == ["declaredMethod", "parentMethod"] as Set
            def constructors = type("Query").getEnclosedElements(ElementQuery.CONSTRUCTORS)
            assert constructors.size() == 1
            assert constructors[0].declaringType.name == "app.Query"
            assert constructors[0].parameters*.name == ["name", "count"]
            assert constructors[0].parameters*.type*.name == ["java.lang.String", "int"]

            // a static field stays in JavaScript
            ClassElement contact = type("Contact")
            assert contact.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared())*.name == ["name", "id"]
            assert contact.getEnclosedElements(ElementQuery.ALL_FIELDS)*.name as Set == ["id", "name", "created"] as Set
            assert contact.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance())*.name as Set == ["id", "name", "created"] as Set
            assert contact.findField("id").get().type.name == "int"
            assert contact.findField("name").get().hasStereotype("jakarta.validation.Constraint")
            assert contact.findField("created").get().declaringType.name == "app.Base"
            assert contact.getEnclosedElement(ElementQuery.ALL_FIELDS.annotated { it.hasStereotype("jakarta.validation.Constraint") }).get().name == "name"
        }
    }

    void "a method that overrides one has the annotations of that one and of its parameters"() {
        given:
        java('''
package contracts;

public interface Runs {
    void run();
}
''')

        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { SingleResult } from "java:io.micronaut.core.async.annotation";
import { Post } from "java:io.micronaut.http.annotation";
import { NotBlank } from "java:jakarta.validation.constraints";
import type { Runs } from "java:contracts";
import { provided } from "micronaut";

@Introspected
export class Pet {
    name = "";
}

export abstract class PetOperations {
    @Post
    @SingleResult
    save(name: string): Promise<Pet> {
        return provided();
    }
}

export abstract class PetClient extends PetOperations {
    override save(name: string): Promise<Pet> {
        return provided();
    }
}

export class Repository {
    save(@NotBlank name: string): string {
        return name;
    }
}

export class DefaultRepository extends Repository {
    override save(name: string): string {
        return name;
    }
}

export interface Deep {
    run(): void;
}

export interface Contract {
    run(): void;
}

export class Parent implements Deep {
    run(): void {
    }
}

export class Child extends Parent implements Contract, Runs {
    stop(): void {
    }
}
''') { type ->
            def save = { String name -> type(name).getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared()).find { it.name == "save" } }
            MethodElement client = save("PetClient")
            assert client.annotationMetadata.hasAnnotation("io.micronaut.core.async.annotation.SingleResult")
            assert client.annotationMetadata.hasAnnotation("io.micronaut.http.annotation.Post")
            assert client.annotationMetadata.hasStereotype("io.micronaut.http.annotation.HttpMethodMapping")
            assert client.methodAnnotationMetadata.hasAnnotation("io.micronaut.core.async.annotation.SingleResult")
            assert client.methodAnnotationMetadata.hasAnnotation("io.micronaut.http.annotation.Post")

            MethodElement repository = save("DefaultRepository")
            assert repository.parameters[0].hasAnnotation(NotBlank)
            assert repository.overriddenMethods*.declaringType*.name == ["app.Repository"]
            assert repository.overriddenMethods.first().parameters[0].hasAnnotation(NotBlank)

            MethodElement run = type("Child").getEnclosedElements(ElementQuery.ALL_METHODS.named("run")).find { it.declaringType.name == "app.Parent" }
            assert run.overriddenMethods*.declaringType*.name == ["app.Deep", "app.Contract", "contracts.Runs"]
        }
    }

    void "the annotations of a method of a data class and of its Java type are those of the source"() {
        expect:
        buildClassElement("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Min } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Introspected
export class Counted {
    counts: int[] = [];

    run(plain: int, @Min(2) annotated: int): int {
        return plain;
    }
}
''', "Counted") { ClassElement element ->
            def run = element.findMethod("run").get()
            assert run.parameters[0].type.primitive
            assert run.parameters[0].annotationMetadata.isEmpty()
            assert run.parameters[1].intValue(Min).asInt == 2
            assert run.parameters[1].type.name == "int"
            assert element.hasAnnotation(Introspected)
            assert element.beanProperties[0].genericType.firstTypeArgument.get().name == "java.lang.Integer"
            return true
        }
    }
}
