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
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.FieldElement
import io.micronaut.inject.ast.GenericPlaceholderElement

/**
 * The generic types of the elements of TypeScript, written as Java writes them. TypeScript has no wildcard, and its
 * arrays are lists.
 */
class GenericModelSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String IMPORTS = '''
import { Introspected } from "java:io.micronaut.core.annotation";
import { AbstractList, ArrayList } from "java:java.util";
import type { List } from "java:java.util";
import type { Supplier } from "java:java.util.function";
import type { CharSequence } from "java:java.lang";
import type { bytes, int } from "micronaut";
'''

    // the types of the fields of a data class, the last declared of the source, by their names
    private Map<String, String> fieldTypes(String source, String className = "Test", Closure<ClassElement> owner = { it }) {
        return buildClassElement("example", IMPORTS + source, className) { ClassElement element ->
            ((ClassElement) owner.call(element)).fields.collectEntries { FieldElement field -> [field.name, reconstructTypeSignature(field.genericType)] }
        }
    }

    void "the types of fields"() {
        expect:
        fieldTypes('''
@Introspected
export class Test<T> {
    a!: string;
    b!: bytes;
    c!: string[];
    d!: T[];
    e!: T[][];
    f!: Map<string, T>;
    g!: Record<string, T[]>;
    h!: Set<int>;
    i!: T;
    j!: string | null;
    k!: List<any>;
    l!: int[][];
    m!: T | null;
}
''') == [
            a: "String",
            b: "byte[]",
            c: "List<String>",
            d: "List<T>",
            e: "List<List<T>>",
            f: "Map<String, T>",
            g: "Map<String, List<T>>",
            h: "Set<Integer>",
            i: "T",
            j: "String",
            k: "List<Object>",
            l: "List<List<Integer>>",
            m: "T"
        ]
    }

    void "a type parameter that has a default is given what it is bound by where it is given no argument"() {
        expect:
        fieldTypes('''
@Introspected
export class Box<T, U extends CharSequence = string, V = number> {
    t!: T;
    u!: U;
    v!: V;
}

@Introspected
export class Test {
    one!: Box<int>;
    two!: Box<int, string>;
    three!: Box<int, string, string>;
}
''') == [
            one: "Box<Integer, CharSequence, Object>",
            two: "Box<Integer, String, Object>",
            three: "Box<Integer, String, String>"
        ]
    }

    void "the super type #superType and an interface of it"() {
        expect:
        buildClassElement("example", IMPORTS + """
export abstract class Test<T> extends AbstractList<$superType> {
}
""", "Test") { reconstructTypeSignature(it.superType.get()) } == "AbstractList<$java>"
        buildClassElement("example", IMPORTS + """
export abstract class Implementing<T> implements Supplier<$superType> {
    abstract get(): $superType;
}
""", "Implementing") { element -> element.interfaces.collect { reconstructTypeSignature(it) } }.contains("Supplier<$java>" as String)

        where:
        superType  || java
        "string"   || "String"
        "T"        || "T"
        "string[]" || "List<String>"
        "any"      || "Object"
    }

    void "an interface of an array of a type variable"() {
        expect:
        buildClassElement("example", IMPORTS + '''
export abstract class Implementing<T> implements Supplier<T[]> {
    abstract get(): T[];
}
''', "Implementing") { element -> element.interfaces.collect { reconstructTypeSignature(it) } }.contains("Supplier<List<T>>")
    }

    void "a Java class of an array of a type variable is the super type"() {
        expect:
        buildClassElement("example", IMPORTS + '''
export abstract class Test<T> extends AbstractList<T[]> {
}
''', "Test") { reconstructTypeSignature(it.superType.get()) } == "AbstractList<List<T>>"
    }

    void "the type variables of a class and of a method: #declared"() {
        when:
        List<String> variables = buildClassElement("example", IMPORTS + """
export abstract class Test<A, $declared> {
    method<$declared>(): void {
    }

    other<${declared.replace("T", "U")}>(): void {
    }
}
""", "Test") { ClassElement element ->
            [reconstructTypeSignature(element.declaredGenericPlaceholders[1], true)] + ["method", "other"].collect { name ->
                def method = element.getEnclosedElement(ElementQuery.ALL_METHODS.named(name)).get()
                reconstructTypeSignature(method.declaredTypeVariables[0], true)
            }
        }

        then:
        variables == [java, java, java.replace("T", "U")]

        where:
        declared                 || java
        "T"                      || "T"
        "T extends CharSequence" || "T extends CharSequence"
        "T extends A"            || "T extends A"
        "T extends any[]"        || "T extends List<Object>"
        "T extends T[]"          || "T extends List<T>"
        "T extends A[]"          || "T extends List<A>"
        "T extends string"       || "T extends String"
    }

    void "the fields of a generic class that is named with a type"() {
        expect:
        fieldTypes('''
@Introspected
export class Wrapper {
    test!: Test<string>;
}

@Introspected
export class Test<T> {
    a!: string;
    b!: string[];
    c!: T[];
    d!: T[][];
    e!: T;
    f!: Map<string, T>;
}
''', "Wrapper") { it.fields[0].genericType } == [a: "String", b: "List<String>", c: "List<String>", d: "List<List<String>>", e: "String", f: "Map<String, String>"]
    }

    void "the fields of a generic class that is named with a type variable"() {
        when:
        Map<String, String> types = fieldTypes('''
@Introspected
export class Wrapper<U> {
    test!: Test<U>;
}

@Introspected
export class Test<T> {
    a!: string;
    b!: string[];
    c!: T[];
    d!: T[][];
}
''', "Wrapper") { it.fields[0].genericType }

        then:
        types.a == "String"
        types.b == "List<String>"
        types.c in ["List<T>", "List<U>"]
        types.d in ["List<List<T>>", "List<List<U>>"]
    }

    void "a super type that is named with #parameters"() {
        given:
        String source = IMPORTS + """
export class Sup<T> {
}

export class Sub<U> extends Sup<$parameters> implements SupInterface<$parameters> {
    get(): $parameters {
        return null!;
    }
}

export interface SupInterface<T> {
    get(): T;
}
"""

        expect: "as the class names it"
        buildClassElement("example", source, "Sub") { ClassElement element ->
            [reconstructTypeSignature(element.superType.get()), reconstructTypeSignature(element.interfaces.find { it.simpleName == "SupInterface" })]
        } == ["Sup<$unbound>", "SupInterface<$unbound>"]

        and: "and as it is where the class is given a type argument"
        buildClassElement("example", source, "Sub") { ClassElement element ->
            ClassElement named = element.withTypeArguments([ClassElement.of(String)])
            [reconstructTypeSignature(named.superType.get()), reconstructTypeSignature(named.interfaces.find { it.simpleName == "SupInterface" })]
        } == ["Sup<$bound>", "SupInterface<$bound>"]

        where:
        parameters        || unbound           | bound
        "string"          || "String"          | "String"
        "U"               || "U"               | "String"
        "U[]"             || "List<U>"         | "List<String>"
        "Map<string, U>"  || "Map<String, U>"  | "Map<String, String>"
    }

    void "a type variable is replaced by a type or by nothing"() {
        given:
        String source = IMPORTS + '''
@Introspected
export class Test<T> {
    a!: string;
    b!: T[];
    c!: Map<string, T>;
    d!: T;
}
'''
        def folded = { ClassElement replacement ->
            buildClassElement("example", source, "Test") { ClassElement element ->
                element.fields.findAll { replacement != null || it.name != "d" }.collectEntries { field ->
                    [field.name, reconstructTypeSignature(field.type.foldBoundGenericTypes {
                        it != null && it.isGenericPlaceholder() && ((GenericPlaceholderElement) it).variableName == "T" ? replacement : it
                    })]
                }
            }
        }

        expect:
        folded(ClassElement.of(String)) == [a: "String", b: "List<String>", c: "Map<String, String>", d: "String"]
        folded(null) == [a: "String", b: "List", c: "Map"]
    }

    void "a list of anything is a list of objects, and neither raw nor of a wildcard"() {
        expect:
        buildClassElement("example", IMPORTS + '''
@Introspected
export class Test {
    objects!: any[];
    strings!: string[];
}
''', "Test") { ClassElement element ->
            element.fields.collect { field ->
                def argument = field.genericType.typeArguments["E"]
                [argument.type.name, argument.rawType, argument.wildcard, argument.genericPlaceholder, field.genericType.boundGenericTypes.size()]
            }
        } == [["java.lang.Object", false, false, false, 1], ["java.lang.String", false, false, false, 1]]
    }

    void "a list of the type variable of a base class"() {
        expect:
        buildClassElement("example", IMPORTS + '''
@Introspected
export class Base<T> {
    objects!: any[];
    items!: T[];
}

@Introspected
export class Test extends Base<string> {
}
''', "Test") { ClassElement element ->
            def field = element.beanProperties.find { it.name == "items" }
            def raw = field.type.typeArguments["E"]
            def generic = field.genericType.typeArguments["E"]
            [raw.rawType, raw.wildcard, reconstructTypeSignature(field.genericType), generic.type.name, generic.rawType, generic.wildcard]
        } == [false, false, "List<String>", "java.lang.String", false, false]
    }

    void "a field of a type variable and one of bytes keep what they hold"() {
        given:
        ApplicationContext context = buildContext('''
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { bytes } from "micronaut";

@Introspected
export class Box<T> {
    value!: T;
    maybe: T | null = null;
    all: T[] = [];
    raw!: bytes;

    put(value: T): void {
        this.value = value;
        this.all = [value, value];
    }
}

@Introspected
export class Sealed {
    constructor(readonly raw: bytes, readonly missing: bytes | null) {
    }
}

@Singleton
export class Boxes {
    fill(raw: bytes): Box<string> {
        const box = new Box<string>();
        box.put("tea");
        box.raw = raw;
        return box;
    }

    describe(box: Box<string>): string {
        return `${box.value} ${box.maybe} ${box.all.length} ${box.raw.length}`;
    }

    seal(raw: bytes): Sealed {
        return new Sealed(raw, null);
    }

    size(sealed: Sealed): string {
        return `${sealed.raw.length} ${sealed.missing}`;
    }
}
''')
        def boxes = getBean(context, "app.Boxes")
        def box = boxes.fill([1, 2, 3] as byte[])
        def sealed = boxes.seal([4, 5] as byte[])

        expect:
        box.value == "tea"
        box.all == ["tea", "tea"]
        box.raw == [1, 2, 3] as byte[]
        boxes.describe(box) == "tea null 2 3"
        sealed.raw == [4, 5] as byte[]
        sealed.missing == null
        boxes.size(sealed) == "2 null"

        when: "a method of the copy assigns the field"
        box.put("coffee")

        then:
        box.value == "coffee"
        box.raw == [1, 2, 3] as byte[]

        cleanup:
        context?.close()
    }
}
