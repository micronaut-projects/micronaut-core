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

/**
 * The closure of the supertypes of a TypeScript class: the counterpart of the Java and Python {@code AllSuperTypesSpec}.
 */
class AllSuperTypesSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String TYPES = '''
import type { List } from "java:java.util";
import { HashMap } from "java:java.util";
import type { Function } from "java:java.util.function";
import type { int } from "micronaut";

export interface View<V> {
    view(value: V): V;
}

export interface Named {
    name(): string;
}

export interface Titled extends Named {
    title(): string;
}

export abstract class Box<T> implements View<T>, Named {
    abstract view(value: T): T;
    abstract name(): string;
}

export abstract class Mid<X> extends Box<X> implements Titled {
    abstract title(): string;
}

export abstract class Leaf extends Mid<string> {
}

export abstract class Diamond extends Box<string> implements Titled, Named {
    abstract title(): string;
}

export class Swapped<K, V> extends HashMap<V, K> {
}

export abstract class Ordered<T extends View<T>> extends Box<T> {
}

export abstract class Lists extends Box<string[]> {
}

export abstract class Echo implements Function.Required<string, string> {
    abstract apply(value: string): string;
}

export class Plain implements Named {
    name(): string {
        return "plain";
    }
}

export abstract class Holder {
    abstract box(): Box<string>;
    abstract swapped(): Swapped<string, int>;
    abstract list(): List<string>;
    abstract array(): string[];
    abstract boxes(): Box<string>[];
    abstract primitive(): int;
}

export class Holding<X> {
    box(box: Box<X>): void {
    }
}

export class Child extends Holding<string[]> {
}
'''

    // what the build adds to the Java type of a class that extends no other class of the application
    private static final String HOLDER = "io.micronaut.context.typescript.JsBeanHolder"

    private static final List<String> LIST = ["java.util.List<%s>", "java.util.SequencedCollection<%s>", "java.util.Collection<%s>", "java.lang.Iterable<%s>", "java.lang.Object"]

    void "the closure of a class binds the variables of its supertypes along the path"() {
        expect:
        closure("Leaf") == ["test.Leaf", "test.Mid<java.lang.String>", "test.Box<java.lang.String>", HOLDER, "test.View<java.lang.String>", "test.Named", "test.Titled", "java.lang.Object"]
        closure("Lists") == ["test.Lists", "test.Box<java.util.List<java.lang.String>>", HOLDER, "test.View<java.util.List<java.lang.String>>", "test.Named", "java.lang.Object"]
    }

    void "the closure of a type that is named with arguments binds the variables of its supertypes to them"() {
        when:
        Map<String, List<String>> closures = buildClassElement("test", TYPES, "Holder") { ClassElement holder ->
            holder.methods.collectEntries { [it.name, closure(it.genericReturnType)] }
        }

        then:
        closures.box == ["test.Box<java.lang.String>", HOLDER, "test.View<java.lang.String>", "test.Named", "java.lang.Object"]
        closures.swapped == ["test.Swapped<java.lang.String, java.lang.Integer>", "java.util.HashMap<java.lang.Integer, java.lang.String>",
                             "java.util.AbstractMap<java.lang.Integer, java.lang.String>", "java.util.Map<java.lang.Integer, java.lang.String>", "java.lang.Cloneable",
                             "java.io.Serializable", HOLDER, "java.lang.Object"]
        closures.list == LIST.collect { String.format(it, "java.lang.String") }

        and: "an array is a list to Java, and a primitive has no supertypes"
        closures.array == closures.list
        closures.boxes == LIST.collect { String.format(it, "test.Box<java.lang.String>") }
        closures.primitive == ["int"]
    }

    void "an interface reached by both sides of a diamond is listed once, where it is reached first"() {
        expect:
        closure("Diamond") == ["test.Diamond", "test.Box<java.lang.String>", HOLDER, "test.View<java.lang.String>", "test.Named", "test.Titled", "java.lang.Object"]
    }

    void "a type parameter that nothing binds stays a placeholder with its bound"() {
        when:
        List<String> rendered = buildClassElement("test", TYPES, "Ordered") { ClassElement ordered ->
            List<ClassElement> types = ordered.allSuperTypes
            def variable = types.find { it.name == "test.View" }.typeArguments["V"]
            assert variable instanceof GenericPlaceholderElement
            assert variable.variableName == "T"
            assert render(variable.bounds[0]) == "test.View<T>"
            types.collect { render(it) }
        }

        then:
        rendered == ["test.Ordered<T>", "test.Box<T>", HOLDER, "test.View<T>", "test.Named", "java.lang.Object"]
    }

    void "a Java supertype is walked as Java declares it"() {
        expect:
        closure("Echo") == ["test.Echo", HOLDER, "java.util.function.Function<java.lang.String, java.lang.String>", "java.lang.Object"]
    }

    void "a variable of a class is what a class that extends it says it is, in a type that names it"() {
        expect:
        buildClassElement("test", TYPES, "Child") { ClassElement child ->
            closure(child.findMethod("box").get().parameters[0].genericType)
        } == ["test.Box<java.util.List<java.lang.String>>", HOLDER, "test.View<java.util.List<java.lang.String>>", "test.Named", "java.lang.Object"]
    }

    void "a type without its arguments, which a visitor can make of one, has supertypes without arguments"() {
        when:
        List<String> rendered = buildClassElement("test", TYPES, "Holder") { ClassElement holder ->
            List<ClassElement> types = holder.findMethod("box").get().genericReturnType.withTypeArguments([:]).allSuperTypes
            assert types[0].rawType
            assert types[2].rawType
            types.collect { render(it) }
        }

        then:
        rendered == ["test.Box", HOLDER, "test.View", "test.Named", "java.lang.Object"]
    }

    void "the Object listed last is assignable as Object"() {
        expect:
        buildClassElement("test", TYPES, "Plain") { ClassElement plain ->
            def object = plain.allSuperTypes.last()
            assert object.name == "java.lang.Object"
            assert object.isAssignable("java.lang.Object")
            assert object.isAssignable(Object)
            assert object.isAssignable(ClassElement.of(Object))
            assert !object.isAssignable(Runnable)
            true
        }
    }

    void "a lattice of diamonds is walked once"() {
        given:
        String source = "export interface A0 { a0(): void; }\nexport interface B0 { b0(): void; }\n" +
            (1..14).collect { "export interface A$it extends A${it - 1}, B${it - 1} { }\nexport interface B$it extends A${it - 1}, B${it - 1} { }\n" }.join("") +
            "export interface Top extends A14, B14 { }\n"

        when:
        List<String> names = buildClassElement("test", source, "Top") { ClassElement top -> top.allSuperTypes*.name }

        then:
        names.size() == 32
        names.toUnique() == names
        names[1] == "test.A14"
        names[2] == "test.A13"
        names.last() == "java.lang.Object"
    }

    private List<String> closure(String simpleName) {
        return buildClassElement("test", TYPES, simpleName) { ClassElement element -> closure(element) }
    }

    private static List<String> closure(ClassElement type) {
        return type.allSuperTypes.collect { render(it) }
    }

    // A type as its name and arguments, an unbound variable as its name
    private static String render(ClassElement type) {
        if (type instanceof GenericPlaceholderElement placeholder && placeholder.resolved.isEmpty()) {
            return placeholder.variableName + "[]" * type.arrayDimensions
        }
        String dimensions = "[]" * type.arrayDimensions
        if (type.rawType || type.typeArguments.isEmpty()) {
            return type.name + dimensions
        }
        return type.name + "<" + type.typeArguments.values().collect { render(it) }.join(", ") + ">" + dimensions
    }
}
