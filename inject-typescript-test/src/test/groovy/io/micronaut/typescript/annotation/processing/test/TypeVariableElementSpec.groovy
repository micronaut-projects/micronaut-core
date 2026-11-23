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

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.PrimitiveElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

import java.util.function.Function

/**
 * What the elements of TypeScript types say of generics, of nullability, and of the Java type a type stands for.
 */
class TypeVariableElementSpec extends AbstractTypeScriptTypeElementSpec {

    private Closure<?> inspection
    private Throwable failure

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        if (inspection == null) {
            return []
        }
        return [new TypeElementVisitor<Object, Object>() {
            private boolean inspected

            @Override
            void visitClass(ClassElement element, VisitorContext context) {
                if (!inspected && element.name.startsWith("app.")) {
                    inspected = true
                    try {
                        inspection.call({ String name -> context.getClassElement("app." + name).get() })
                    } catch (Throwable e) {
                        failure = e
                    }
                }
            }
        }]
    }

    // Runs the inspection on the elements of the source while it is compiled
    private boolean inspect(String source, Closure<?> inspection) {
        this.inspection = inspection
        this.failure = null
        try {
            buildOutput("app", source)
        } finally {
            this.inspection = null
        }
        if (failure != null) {
            throw failure
        }
        return true
    }

    void "a type variable of a class is a placeholder, and stays one in the types that name it"() {
        expect:
        inspect('''
export class Box<T> {
    value!: T;
}

export class Holder<T> {
    items(): T[] {
        return [];
    }

    box(): Box<T> {
        return new Box<T>();
    }

    words(): string[] {
        return [];
    }

    counts(): Map<string, number> {
        return new Map();
    }
}
''') { type ->
            ClassElement holder = type("Holder")
            assert holder.declaredGenericPlaceholders*.variableName == ["T"]
            assert type("Box").declaredGenericPlaceholders*.variableName == ["T"]

            def items = holder.findMethod("items").get()
            [items.genericReturnType.typeArguments["E"], items.returnType.typeArguments["E"]].each { argument ->
                assert argument instanceof GenericPlaceholderElement
                assert argument.genericPlaceholder
                assert !argument.rawType
                assert !argument.wildcard
                assert argument.variableName == "T"
                assert argument.declaringElement.get() == holder
            }
            def box = holder.findMethod("box").get()
            [box.genericReturnType.typeArguments["T"], box.returnType.typeArguments["T"]].each { argument ->
                assert argument instanceof GenericPlaceholderElement
                assert argument.variableName == "T"
                assert argument.declaringElement.get() == holder
            }

            // the placeholders a parameterized use of a type declares are those of the type, not what they are bound to
            def words = holder.findMethod("words").get().genericReturnType
            assert words.boundGenericTypes*.name == ["java.lang.String"]
            assert words.declaredGenericPlaceholders*.variableName == ["E"]
            def counts = holder.findMethod("counts").get().genericReturnType
            assert counts.boundGenericTypes*.name == ["java.lang.String", "java.lang.Double"]
            assert counts.declaredGenericPlaceholders*.variableName == ["K", "V"]
        }
    }

    void "a type variable with a bound has the bound and keeps its name"() {
        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";

export class Parent {
    id = 0;
}

@Introspected
export class Entity extends Parent {
    name = "";
}

export class Unrelated {
}

export class Repository {
    saveAll<S extends Entity>(entities: S[]): S[] {
        return entities;
    }

    single<S>(item: S): S[] {
        return [item];
    }
}

export class Other<S extends Entity> {
    saveAll(entities: S[]): S[] {
        return entities;
    }
}
''') { type ->
            def method = type("Repository").findMethod("saveAll").get()
            assert method.declaredTypeVariables*.variableName == ["S"]
            def variable = method.declaredTypeVariables[0]
            def argument = method.genericReturnType.typeArguments["E"]
            assert variable.declaringElement.get() == method
            assert variable.bounds*.name == ["app.Entity"]
            assert variable.name == "app.Entity"
            assert variable.simpleName == "Entity"
            assert variable.hasAnnotation("io.micronaut.core.annotation.Introspected")
            assert variable.isAssignable("app.Entity")
            assert variable.isAssignable("app.Parent")
            assert variable.isAssignable(Object)
            assert !variable.isAssignable("app.Unrelated")
            assert argument instanceof GenericPlaceholderElement
            assert argument.variableName == "S"
            assert argument.name == "app.Entity"
            assert argument.hasAnnotation("io.micronaut.core.annotation.Introspected")
            def parameterArgument = method.parameters[0].genericType.typeArguments["E"]
            assert parameterArgument.name == "app.Entity"
            assert parameterArgument.hasAnnotation("io.micronaut.core.annotation.Introspected")

            def unbound = type("Repository").findMethod("single").get().declaredTypeVariables
            assert unbound*.variableName == ["S"]
            assert unbound[0].name == "java.lang.Object"

            // and one of a class: through a copy of it and through an array of it
            def classVariable = type("Other").findMethod("saveAll").get().parameters[0].genericType.typeArguments["E"]
            assert classVariable instanceof GenericPlaceholderElement
            assert classVariable.variableName == "S"
            assert classVariable.declaringElement.get() == type("Other")
            assert classVariable.hasAnnotation("io.micronaut.core.annotation.Introspected")
            def array = classVariable.withAnnotationMetadata(classVariable.annotationMetadata).toArray()
            assert array instanceof GenericPlaceholderElement
            assert array.arrayDimensions == 1
            assert array.variableName == "S"
            assert array.name == "app.Entity"
            assert array.hasAnnotation("io.micronaut.core.annotation.Introspected")
            assert array.fromArray().arrayDimensions == 0
            assert array.fromArray().variableName == "S"
        }
    }

    void "a placeholder declared as #declaration has the name and the package of its bound"() {
        expect:
        inspect("""
import type { Number as JavaNumber } from "java:java.lang";

export class Repository<$declaration> {
    identity(value: S): S {
        return value;
    }
}
""") { type ->
            def variable = type("Repository").declaredGenericPlaceholders[0]
            assert variable.variableName == "S"
            assert variable.name == bound.name
            assert variable.packageName == bound.packageName
            assert variable.bounds*.name == [bound.name]
            assert variable.isAssignable(Object)
            assert !variable.isAssignable(String)
        }

        where:
        declaration            | bound
        "S"                    | Object
        "S extends JavaNumber" | Number
    }

    void "a class says what the type variables of the types it extends and implements stand for"() {
        expect:
        inspect('''
import type { Function as JavaFunction } from "java:java.util.function";
import { Mapper } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

export class Base<T> {
    protected kept!: T;

    echo(value: T): T {
        return value;
    }
}

export class Derived extends Base<string> {
}

export class Nested extends Base<Map<string, int>> {
}

export class Repo<E, ID> {
    protected first!: E;
    protected id!: ID;
}

@Introspected
export class Person {
    name = "";

    displayName(): string {
        return this.name;
    }
}

export class PersonRepo extends Repo<Person, int> {
}

export class Upper implements JavaFunction.Required<string, string> {
    apply(value: string): string {
        return value.toUpperCase();
    }
}

export class Merge implements Mapper.MergeStrategy {
    merge(current: any, value: any, owner: any, property: string, mapped: string): any {
        return value;
    }
}

export class User {
    echo(value: Repo<string, int>): Repo<string, int> {
        return value;
    }
}
''') { type ->
            def derived = type("Derived")
            def superType = derived.superType.get()
            assert superType.simpleName == "Base"
            assert superType.typeArguments["T"].name == "java.lang.String"
            def echo = derived.methods.find { it.name == "echo" }
            assert echo.genericReturnType.name == "java.lang.String"
            assert echo.returnType.name == "java.lang.Object"
            assert echo.parameters[0].genericType.name == "java.lang.String"
            assert echo.parameters[0].type.name == "java.lang.Object"

            def nested = type("Nested").superType.get().typeArguments["T"]
            assert nested.name == "java.util.Map"
            assert nested.boundGenericTypes*.name == ["java.lang.String", "java.lang.Integer"]

            def arguments = type("PersonRepo").getTypeArguments("app.Repo")
            assert arguments["E"].simpleName == "Person"
            assert arguments["E"].beanProperties*.name == ["name"]
            assert arguments["E"].methods*.name.contains("displayName")
            assert arguments["ID"].name == "java.lang.Integer"

            def upper = type("Upper")
            assert upper.superType.isEmpty()
            def function = upper.interfaces.find { it.name == Function.name }
            assert function.typeArguments["T"].name == "java.lang.String"
            assert function.typeArguments["R"].name == "java.lang.String"
            assert upper.getTypeArguments(Function)["R"].name == "java.lang.String"
            assert type("Merge").interfaces*.name.contains('io.micronaut.context.annotation.Mapper$MergeStrategy')

            def method = type("User").methods.find { it.name == "echo" }
            assert method.genericReturnType.name == "app.Repo"
            assert method.genericReturnType.firstTypeArgument.get().name == "java.lang.String"
            assert method.returnType.name == "app.Repo"
            assert method.parameters[0].genericType.name == "app.Repo"
            assert method.parameters[0].type.name == "app.Repo"
        }
    }

    void "a class that extends a Java class is assignable to the supertypes of that class"() {
        given:
        java('''
package plugins;

public interface Named {
    default String name() {
        return getClass().getSimpleName();
    }
}
''', '''
package plugins;

public interface Plugin<T> {
    T configure(T value);
}
''', '''
package plugins;

public interface NamedPlugin<T> extends Plugin<T>, Named {
}
''', '''
package plugins;

public abstract class AbstractPlugin<T> implements NamedPlugin<T> {
}
''')

        expect:
        inspect('''
import { AbstractPlugin } from "java:plugins";

export class UpperPlugin extends AbstractPlugin<string> {
    configure(value: string): string {
        return value.toUpperCase();
    }
}

export class SubPlugin extends UpperPlugin {
}
''') { type ->
            def sub = type("SubPlugin")
            [sub, sub.superType.get()].each { ClassElement element ->
                ["plugins.AbstractPlugin", "plugins.NamedPlugin", "plugins.Plugin", "plugins.Named", "java.lang.Object"].each {
                    assert element.isAssignable(it)
                }
                assert !element.isAssignable(CharSequence)
            }
            def arguments = sub.allTypeArguments
            assert arguments["plugins.AbstractPlugin"]["T"].name == "java.lang.String"
            assert arguments["plugins.Plugin"]["T"].name == "java.lang.String"
        }
    }

    void "the Java types the types of a signature stand for"() {
        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";
import type { JavaFuture, bytes, int, long } from "micronaut";

@Introspected
export class Note {
    text: string | null = null;
}

export class Item {
}

export class Service {
    async load(): Promise<Note> {
        return new Note();
    }

    nested(): string[][][] {
        return [];
    }

    update(fields: Record<string, any>): object {
        return fields;
    }

    set(): Set<string> {
        return new Set();
    }

    ids(values: Set<int>): Set<int> {
        return values;
    }

    save(data: bytes): bytes {
        return data;
    }

    items(): Item[] {
        return [];
    }

    maybeItems(): Item[] | null {
        return null;
    }

    calculate(count: int, enabled: boolean, ratio: number, total: long): int {
        return count;
    }

    notes(notes: Note[]): Note[] {
        return notes;
    }

    note(note: Note): Note {
        return note;
    }

    given(): JavaFuture<string> {
        throw new Error();
    }

    maybeGiven(): JavaFuture<string | null> {
        throw new Error();
    }
}
''') { type ->
            def method = { String name -> type("Service").findMethod(name).get() }
            // the definition of the bean calls by the return type, the Java type of the class declares the generic one
            [method("load").returnType, method("load").genericReturnType].each {
                assert it.name == "java.util.concurrent.CompletionStage"
                assert it.typeArguments["T"].name == "app.Note"
            }
            [method("nested").returnType, method("nested").genericReturnType].each { list ->
                def level = list
                (1..3).each {
                    assert level.name == "java.util.List"
                    assert !level.genericPlaceholder
                    assert !level.wildcard
                    level = level.typeArguments["E"]
                }
                assert level.name == "java.lang.String"
                assert !level.genericPlaceholder
                assert !level.wildcard
                assert list.isAssignable(Iterable)
                assert list.isAssignable(List)
            }
            def fields = method("update").parameters[0].genericType
            assert fields.name == "java.util.Map"
            assert fields.boundGenericTypes*.name == ["java.lang.String", "java.lang.Object"]
            [method("set").returnType, method("ids").returnType, method("ids").parameters[0].type].each {
                assert it.isAssignable(Set)
                assert it.isAssignable(Iterable)
            }
            assert method("set").returnType.firstTypeArgument.get().name == "java.lang.String"
            assert method("ids").returnType.firstTypeArgument.get().name == "java.lang.Integer"
            assert method("ids").parameters[0].type.firstTypeArgument.get().name == "java.lang.Integer"
            [method("save").parameters[0].type, method("save").parameters[0].genericType, method("save").returnType].each {
                assert it.name == "byte"
                assert it.array
                assert it.arrayDimensions == 1
            }
            assert method("maybeItems").returnType.isAssignable(method("items").returnType)

            def calculate = method("calculate")
            assert calculate.returnType.name == "int"
            assert calculate.returnType.canonicalName == "int"
            assert calculate.returnType.primitive
            assert calculate.parameters*.type*.name == ["int", "boolean", "double", "long"]
            assert calculate.parameters*.type.every { it.primitive && !it.nullable }
            assert calculate.parameters[0].type == PrimitiveElement.INT
            assert PrimitiveElement.INT == calculate.parameters[0].type
            assert calculate.parameters[1].type == PrimitiveElement.BOOLEAN
            [PrimitiveElement.BOOLEAN, PrimitiveElement.VOID, PrimitiveElement.BOOLEAN.withArrayDimensions(4)].each {
                assert type("Item") != it
                assert it != type("Item")
            }

            // the annotations of a class of TypeScript are those of the type wherever a signature names it
            [method("note").returnType, method("note").genericReturnType, method("note").parameters[0].type, method("note").parameters[0].genericType,
                method("notes").genericReturnType.firstTypeArgument.get(), method("notes").parameters[0].genericType.firstTypeArgument.get()].each {
                assert it.name == "app.Note"
                assert it.hasAnnotation("io.micronaut.core.annotation.Introspected")
            }
            assert !method("given").genericReturnType.firstTypeArgument.get().isNullable()
            assert method("maybeGiven").genericReturnType.firstTypeArgument.get().isNullable()
        }
    }

    void "a property that may be absent is nullable and of its type, and a collection keeps what it holds"() {
        expect:
        inspect('''
import { Introspected } from "java:io.micronaut.core.annotation";

export enum PetType {
    DOG = "dog",
    CAT = "cat"
}

@Introspected
export class Message {
    room: Room | null = null;
    type: PetType | null = null;
    kind: PetType = PetType.CAT;
}

@Introspected
export class Room {
    name = "";
    messages: Message[] | null = null;
}
''') { type ->
            def property = { String name, String of -> type(of).beanProperties.find { it.name == name } }
            assert property("room", "Message").type.name == "app.Room"
            assert property("room", "Message").isNullable()
            assert property("messages", "Room").type.name == "java.util.List"
            assert property("messages", "Room").isNullable()
            assert property("messages", "Room").type.firstTypeArgument.get().name == "app.Message"
            assert property("messages", "Room").genericType.firstTypeArgument.get().name == "app.Message"
            assert property("type", "Message").genericType.isEnum()
            assert property("type", "Message").genericType.values() == ["DOG", "CAT"]
            assert property("type", "Message").isNullable()
            assert property("kind", "Message").genericType.isEnum()
            assert !property("kind", "Message").isNullable()
        }
    }
}
