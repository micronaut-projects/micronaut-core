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

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanIntrospectionReference
import io.micronaut.core.beans.BeanIntrospector
import io.micronaut.core.beans.BeanPropertyMember
import io.micronaut.core.type.TypeHierarchies
import io.micronaut.core.type.TypeHierarchy
import io.micronaut.core.type.Argument
import io.micronaut.core.type.GenericPlaceholder
import jakarta.validation.constraints.NotNull

import java.lang.annotation.ElementType
import java.util.function.Predicate
import java.util.function.Supplier

/**
 * What an introspection describes when it is asked to: the constructors, the members of a property, the hierarchy of
 * the type. The counterpart of those parts of the Java {@code BeanIntrospectionSpec}, of {@code BeanTypeHierarchySpec},
 * {@code BeanMethodDeclarationsSpec} and {@code TypeHierarchyRecordSpec}.
 */
class BeanIntrospectionDetailsSpec extends AbstractTypeScriptTypeElementSpec {

    void "every constructor of a data class is described where the introspection asks for them"() {
        given:
        Closure<String> source = { String members -> """
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotNull, Size } from "java:jakarta.validation.constraints";
import type { int } from "micronaut";

@Introspected$members
export class Order {
    constructor(name: string);
    constructor(name: string, quantity: int);
    constructor(@NotNull @Size({ max: 5 }) readonly name: string, readonly quantity: int = 1, readonly note: string | null = null) {
    }

    @Executable
    describe(): string {
        return "order:" + this.name;
    }
}
""" }
        BeanIntrospection baseline = buildBeanIntrospection("app", "Order", source(""))
        BeanIntrospection described = buildBeanIntrospection("app", "Order", source("({ constructors: true })"))

        expect: "the one that creates the object comes first, and stays the one that does"
        baseline.constructors.size() == 1
        described.constructors.size() == 3
        described.constructor.arguments*.name == ["name", "quantity", "note"]
        described.constructors[0].arguments.length == described.constructor.arguments.length
        described.constructors*.arguments*.length.toSorted() == [1, 2, 3]
        described.constructorArguments.length == baseline.constructorArguments.length
        described.isBuildable() == baseline.isBuildable()

        and: "with the annotations of the parameters"
        def whole = described.constructors.find { it.arguments.length == 3 }
        whole.arguments[0].annotationMetadata.hasAnnotation(NotNull)
        whole.arguments[0].annotationMetadata.intValue("jakarta.validation.constraints.Size", "max").orElse(0) == 5 ||
            whole.arguments[0].annotationMetadata.getAnnotationValuesByName("jakarta.validation.constraints.Size")[0].intValue("max").asInt == 5
        whole.arguments[2].isNullable()

        and: "each creates an object, which has the literal defaults of what it leaves out"
        def one = described.constructors.find { it.arguments.length == 1 }.instantiate("abc")
        described.getRequiredProperty("name", String).get(one) == "abc"
        described.getRequiredProperty("quantity", int).get(one) == 1
        described.getRequiredProperty("note", String).get(one) == null
        described.getRequiredProperty("quantity", int).get(described.constructors.find { it.arguments.length == 2 }.instantiate("abc", 7)) == 7

        and: "the methods stay the methods"
        baseline.beanMethods*.name == ["describe"]
        described.beanMethods*.name == ["describe"]
    }

    void "a property lists its field, its getter and its setter where the introspection asks for members"() {
        given:
        Closure<String> source = { String members -> """
import { Introspected } from "java:io.micronaut.core.annotation";
import { NotNull, Size } from "java:jakarta.validation.constraints";

@Introspected$members
export class Person {
    @NotNull
    name = "";

    constructor(@Size({ max: 5 }) readonly code: string) {
    }
}
""" }
        BeanIntrospection plain = buildBeanIntrospection("app", "Person", source(""))
        BeanIntrospection described = buildBeanIntrospection("app", "Person", source("({ members: true })"))
        List<BeanPropertyMember> members = described.getProperty("name").get().members
        def person = described.instantiate("x")

        expect:
        !plain.separatesDeclarations()
        plain.getProperty("name").get().members.empty
        described.separatesDeclarations()
        members*.name == ["name", "getName", "setName"]
        members*.elementType == [ElementType.FIELD, ElementType.METHOD, ElementType.METHOD]
        members.every { it.declaringType == described.beanType }
        described.getProperty("code").get().members*.name == ["code", "getCode"]

        and: "the decorators are those of the field: the accessors are written by the build"
        members[0].annotationMetadata.hasAnnotation(NotNull)
        !members[2].annotationMetadata.hasAnnotation(NotNull)

        and: "the field and the getter are read"
        described.getRequiredProperty("name", String).set(person, "Billy")
        members[0].readable
        members[1].readable
        !members[2].readable
        members[0].read(person) == "Billy"
        members[1].read(person) == "Billy"

        when:
        members[2].read(person)

        then:
        thrown(UnsupportedOperationException)
    }

    void "the members of an inherited property are declared by the class that declares them"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Child", '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const Marker = annotation<{ value: string }>();

@Introspected
export class Parent {
    @Marker("parent")
    name = "";
    @Marker("hidden")
    other = "";
}

@Introspected({ members: true })
export class Child extends Parent {
    @Marker("child")
    override other = "";
}
''')
        Closure<List<String>> describe = { String name ->
            introspection.getProperty(name).get().members.collect { "$it.elementType $it.declaringType.simpleName $it.name" as String }
        }

        expect:
        describe("name") == ["FIELD Parent name", "METHOD Parent getName", "METHOD Parent setName"]
        describe("other").containsAll(["FIELD Child other", "METHOD Child getOther", "METHOD Child setOther"])
        introspection.getProperty("other").get().stringValue("app.Marker").get() == "child"
        introspection.getProperty("other").get().members.find { it.elementType == ElementType.FIELD && it.declaringType.simpleName == "Child" }
            .annotationMetadata.stringValue("app.Marker").get() == "child"
    }

    void "a method of an introspection answers its own declaration apart from the ones it overrides"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("app", "Child", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inherited } from "java:java.lang.annotation";
import { annotation } from "micronaut";
import type { int } from "micronaut";

export const OnType = annotation();
export const OnParent = annotation(Inherited);
export const OnChild = annotation(Inherited);

@Introspected
export class Parent {
    @OnParent
    describe(level: int): string {
        return "parent";
    }
}

@Introspected
@OnType
export class Child extends Parent {
    @Executable
    @OnChild
    override describe(level: int): string {
        return "child";
    }

    @Executable
    other(): string {
        return "other";
    }
}
''')
        def describe = introspection.beanMethods.find { it.name == "describe" }
        def other = introspection.beanMethods.find { it.name == "other" }
        def names = { metadata -> metadata.annotationNames.findAll { it.startsWith("app.On") }.sort() }

        expect:
        names(describe.annotationMetadata) == ["app.OnChild", "app.OnParent", "app.OnType"]
        names(describe.declaredMetadata) == ["app.OnChild", "app.OnParent"]
        names(describe.declaredMethodAnnotationMetadata) == ["app.OnChild"]
        names(other.annotationMetadata) == ["app.OnType"]
        names(other.declaredMethodAnnotationMetadata) == []
    }

    private static final String HIERARCHY = '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Serializable } from "java:java.io";
import type { Comparable } from "java:java.lang";
import type { int } from "micronaut";

export interface Named {
    title(): string;
}

export interface Titled extends Named {
    subtitle(): string;
}

@Introspected
export abstract class Base<T> implements Named, Serializable {
    @Executable
    title(): string {
        return "base";
    }

    abstract value(value: T): T;

    @Executable
    inherited(): void {
    }
}

@Introspected({ hierarchy: true })
export class Child extends Base<string> implements Titled, Comparable<Child> {
    name = "";

    subtitle(): string {
        return "";
    }

    @Executable
    value(value: string): string {
        return value;
    }

    @Executable
    own(count: int): void {
    }

    compareTo(other: Child): int {
        return 0;
    }
}

@Introspected
export class Plain implements Named {
    title(): string {
        return "";
    }
}

@Introspected({ hierarchy: true, annotationMetadata: false })
export class Bare implements Named {
    title(): string {
        return "";
    }
}
'''

    void "an introspection describes the hierarchy of its type where it is asked to"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", HIERARCHY)
        Closure<BeanIntrospection> introspection = { String name -> ((BeanIntrospectionReference) loader.loadClass("app.\$$name\$Introspection").newInstance()).load() }
        BeanIntrospection child = introspection("Child")
        def hierarchy = child.typeHierarchy.orElseThrow()
        def (base, named, titled) = ["Base", "Named", "Titled"].collect { loader.loadClass("app." + it) }
        Class<?> data = loader.loadClass("io.micronaut.context.typescript.JsDataObject")
        def methods = child.beanMethods.collectEntries { [it.name, it] }

        expect: "every type once, depth first. The Java type of a class that is data is a JsDataObject too"
        hierarchy.beanType == child.beanType
        hierarchy.types - [data] == [child.beanType, base, named, Serializable, titled, Comparable]
        hierarchy.contains(base)
        !hierarchy.contains(String)

        and: "what each declares"
        hierarchy.getSuperclass(child.beanType).get() == base
        hierarchy.getSuperclass(base).get() == Object
        !hierarchy.getSuperclass(named).isPresent()
        hierarchy.getInterfaces(child.beanType) == [titled, Comparable]
        hierarchy.getInterfaces(base) - [data] == [named, Serializable]
        hierarchy.getInterfaces(titled) == [named]

        and: "the methods the type declares itself, an override included, and those it inherits"
        methods.keySet() == ["title", "value", "inherited", "own"] as Set
        hierarchy.declaredMethods*.name as Set == ["value", "own"] as Set
        hierarchy.isDeclared(methods.value)
        !hierarchy.isDeclared(methods.title)
        hierarchy.getDeclaringTypes(methods.own) == [child.beanType]
        hierarchy.getDeclaringTypes(methods.title) == [base, named]
        hierarchy.getDeclaringTypes(methods.value) == [child.beanType, base]
        hierarchy.getDeclaringTypes(methods.inherited) == [base]
        child.typeHierarchy.get().is(hierarchy)

        and: "not otherwise"
        !introspection("Plain").typeHierarchy.isPresent()

        and: "without its annotations, where it leaves them out"
        introspection("Bare").annotationMetadata.empty
        introspection("Bare").typeHierarchy.get().types - [data] == [introspection("Bare").beanType, named]
    }

    void "the levels of a method are listed nearest first, also those the introspected type adds to an inherited one"() {
        given:
        java('''
package hierarchies;

public class Target extends Thread {
    public void work(long amount) {
    }
}
''')
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { Runnable } from "java:java.lang";
import { Target } from "java:hierarchies";

export interface Deep {
    run(): void;
}

export interface Mid extends Deep {
    run(): void;
}

export interface Side extends Deep {
    run(): void;
}

export interface Far {
    run(): void;
}

@Introspected({ hierarchy: true })
export class Diamond implements Mid, Side, Far {
    @Executable
    run(): void {
    }
}

@Introspected
export class Parent implements Deep {
    @Executable
    run(): void {
    }
}

@Introspected({ hierarchy: true })
export class Child extends Parent implements Far, Runnable {
}

@Introspected({ classes: [Target], hierarchy: true })
export class Imports {
}
''')
        Closure<BeanIntrospection> introspection = { String name -> ((BeanIntrospectionReference) loader.loadClass("app.\$$name\$Introspection").newInstance()).load() }
        def (mid, deep, side, far, parent) = ["Mid", "Deep", "Side", "Far", "Parent"].collect { loader.loadClass("app." + it) }
        Class<?> data = loader.loadClass("io.micronaut.context.typescript.JsDataObject")
        BeanIntrospection diamond = introspection("Diamond")
        BeanIntrospection child = introspection("Child")
        def imported = introspection('hierarchies_Target').typeHierarchy.orElseThrow()

        expect: "the types once, depth first, and the levels breadth first"
        diamond.typeHierarchy.get().types - [data] == [diamond.beanType, mid, deep, side, far]
        diamond.typeHierarchy.get().getDeclaringTypes(diamond.beanMethods[0]) == [diamond.beanType, mid, side, far, deep]

        and: "an inherited method is declared by its class first"
        child.typeHierarchy.get().types - [data] == [child.beanType, parent, deep, far, Runnable]
        child.typeHierarchy.get().getDeclaringTypes(child.beanMethods[0]) == [parent, far, Runnable, deep]
        !child.typeHierarchy.get().isDeclared(child.beanMethods[0])
        child.typeHierarchy.get().declaredMethods.empty

        and: "a method of another introspection is none of the hierarchy"
        child.typeHierarchy.get().getDeclaringTypes(diamond.beanMethods[0]).empty

        and: "a class of Java that is imported"
        imported.types*.simpleName == ["Target", "Thread", "Runnable"]
        imported.getSuperclass(Thread).get() == Object
    }

    void "the declarations of a method are read from the introspections of its levels, a generic one by its erasure"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { Executable } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { annotation } from "micronaut";

export const Marker = annotation<{ value: string }>();

@Introspected({ hierarchy: true })
export class Repo<T> {
    @Executable
    @Marker("repo")
    save(@Marker("repo-param") item: T): void {
    }

    @Executable
    remove(item: object): void {
    }
}

@Introspected({ hierarchy: true })
export class Middle<X> extends Repo<X> {
}

@Introspected({ hierarchy: true })
export class StringRepo extends Middle<string> {
    @Executable
    @Marker("own")
    override save(item: string): void {
    }
}

export class Outside {
}
''')
        def introspector = new LoaderIntrospector(loader)
        Class<?> repoType = loader.loadClass("app.Repo")
        Class<?> stringRepoType = loader.loadClass("app.StringRepo")
        BeanIntrospection introspection = introspector.findIntrospection(stringRepoType).orElseThrow()
        def hierarchy = introspection.typeHierarchy.orElseThrow()
        def save = introspection.beanMethods.find { it.name == "save" }

        when:
        def overridden = hierarchy.findOverridden(introspector, repoType, "save", String)

        then:
        overridden.present
        overridden.get().arguments[0].type == Object
        overridden.get().arguments[0].isUnresolvedTypeVariable()
        hierarchy.findOverridden(introspector, repoType, "remove", Object).present
        !hierarchy.findOverridden(introspector, repoType, "remove", String).present
        !hierarchy.findOverridden(introspector, loader.loadClass("app.Outside"), "save", String).present

        when:
        def declarations = hierarchy.getMethodDeclarations(introspector, save)

        then: "the own declaration first, with what each declares"
        hierarchy.getDeclaringTypes(save) == [stringRepoType, repoType]
        declarations*.declaringType == [stringRepoType, repoType]
        declarations[0].declaredMethodAnnotationMetadata.stringValue("app.Marker").get() == "own"
        declarations[1].declaredMethodAnnotationMetadata.stringValue("app.Marker").get() == "repo"
        declarations[1].arguments[0].annotationMetadata.stringValue("app.Marker").get() == "repo-param"
        declarations.every { it.returnType.type == void }
    }

    void "a type hierarchy is recorded where it is asked for, of TypeScript classes and of Java ones"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { TypeHierarchyImport } from "java:io.micronaut.core.annotation";
import { ArrayList } from "java:java.util";
import type { Supplier } from "java:java.util.function";

export interface Bound {
    bound(): string;
}

export class Base<T> {
    value(): T | null {
        return null;
    }
}

@TypeHierarchyImport
export class Payload<T extends Bound> extends Base<T> implements Supplier<T> {
    get(): T {
        throw new Error();
    }
}

export interface Top<T> {
    top(): T;
}

export interface Left<T> extends Top<T> {
    left(): T;
}

export interface Right<T> extends Top<T> {
    right(): T;
}

@TypeHierarchyImport({ classes: [ArrayList, Diamond] })
export class Diamond implements Left<string>, Right<string> {
    top(): string {
        return "";
    }

    left(): string {
        return "";
    }

    right(): string {
        return "";
    }
}

export class Swapped<A, B> implements Pair<B, A> {
    first(): B {
        throw new Error();
    }

    second(): A {
        throw new Error();
    }
}

export interface Pair<X, Y> {
    first(): X;
    second(): Y;
}

@TypeHierarchyImport
export class Nested extends Swapped<string[], Map<string, string>> {
}
''')
        TypeHierarchy payload = record(loader, "app.Payload")
        TypeHierarchy diamond = record(loader, "app.Diamond")
        TypeHierarchy arrayList = record(loader, "java.util.ArrayList", "app", "Diamond")
        Closure<List<String>> strings = { Collection<Argument<?>> types -> types.collect { it.getTypeString(true) } - ["JsBeanHolder"] }

        expect: "a bounded variable"
        payload.type == loader.loadClass("app.Payload")
        payload.typeVariables*.variableName == ["T"]
        payload.typeVariables[0] instanceof GenericPlaceholder
        payload.typeVariables[0].type.name == "app.Bound"
        payload.genericSuperclass.get().getTypeString(true) == "Base<T>" || payload.genericSuperclass.get().type.name == "app.Base"
        payload.genericSuperclass.get().typeParameters[0].isUnresolvedTypeVariable()
        payload.genericInterfaces*.type == [Supplier]
        strings(payload.getTypeClosure(Argument.of(payload.type, Integer))) == ["Payload<Integer>", "Base<Integer>", "Supplier<Integer>", "Object"]

        and: "a diamond, each interface once"
        diamond.typeVariables.empty
        strings(diamond.getTypeClosure(Argument.of(diamond.type))) == ["Diamond", "Left<String>", "Top<String>", "Right<String>", "Object"]

        and: "a class of the JDK that a class of the sources asks for"
        arrayList.type == ArrayList
        arrayList.typeVariables*.variableName == ["E"]

        and: "variables that are swapped and nested along the path"
        TypeHierarchy nested = record(loader, "app.Nested")
        strings(nested.getTypeClosure(Argument.of(nested.type))) ==
            ["Nested", "Swapped<List<String>, Map<String, String>>", "Pair<Map<String, String>, List<String>>", "Object"]
    }

    void "each class that asks for the hierarchy of a type has a record of its own, which names the supertypes it leaves out"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { TypeHierarchyImport } from "java:io.micronaut.core.annotation";
import { StringBuilder } from "java:java.lang";
import { ArrayList } from "java:java.util";
import type { Supplier } from "java:java.util.function";

export class Shared implements Supplier<string> {
    get(): string {
        return "";
    }
}

@TypeHierarchyImport({ classes: [ArrayList, StringBuilder, Shared] })
export class First {
}

@TypeHierarchyImport({ classes: [ArrayList, Shared] })
export class Second {
}
''')

        expect:
        ["First", "Second"].every { origin ->
            record(loader, "java.util.ArrayList", "app", origin).type == ArrayList && record(loader, "app.Shared", "app", origin).genericInterfaces*.type.contains(Supplier)
        }
        record(loader, "java.util.ArrayList", "app", "First").omittedSuperTypeNames == []
        record(loader, "java.lang.StringBuilder", "app", "First").omittedSuperTypeNames == ["java.lang.AbstractStringBuilder"]
        record(loader, "java.lang.StringBuilder", "app", "First").genericSuperclass.empty

        when:
        record(loader, "java.lang.StringBuilder", "app", "Second")

        then:
        thrown(ClassNotFoundException)
    }

    void "the generic hierarchy of an introspected type is recorded beside its introspection"() {
        given:
        ClassLoader loader = buildTypeScriptClassLoader("app", '''
import { Introspected } from "java:io.micronaut.core.annotation";

export interface Shape {
    area(): number;
}

@Introspected
export class Base<T> {
    value: T | null = null;
}

@Introspected({ hierarchy: true })
export class Child<T extends Shape> extends Base<T> {
}
''')
        TypeHierarchy recorded = record(loader, "app.Child")

        expect:
        recorded.type.name == "app.Child"
        recorded.typeVariables*.variableName == ["T"]
        recorded.typeVariables[0].type.name == "app.Shape"
        recorded.genericSuperclass.get().type.name == "app.Base"
        recorded.genericSuperclass.get().typeParameters[0].isUnresolvedTypeVariable()
    }

    private static TypeHierarchy record(ClassLoader loader, String typeName, String recordPackage = "app", String origin = typeName.substring(typeName.lastIndexOf('.') + 1)) {
        return (TypeHierarchy) loader.loadClass(TypeHierarchies.recordClassName(typeName, recordPackage, origin)).getConstructor().newInstance()
    }

    static class LoaderIntrospector implements BeanIntrospector {

        private final ClassLoader loader

        LoaderIntrospector(ClassLoader loader) {
            this.loader = loader
        }

        @Override
        Collection<BeanIntrospection<Object>> findIntrospections(Predicate<? super BeanIntrospectionReference<?>> filter) {
            return []
        }

        @Override
        Collection<Class<?>> findIntrospectedTypes(Predicate<? super BeanIntrospectionReference<?>> filter) {
            return []
        }

        @Override
        <T> Optional<BeanIntrospection<T>> findIntrospection(Class<T> beanType) {
            try {
                String name = beanType.packageName + '.$' + beanType.simpleName + '$Introspection'
                return Optional.of((BeanIntrospection<T>) loader.loadClass(name).getDeclaredConstructor().newInstance())
            } catch (ClassNotFoundException ignored) {
                return Optional.empty()
            }
        }
    }
}
