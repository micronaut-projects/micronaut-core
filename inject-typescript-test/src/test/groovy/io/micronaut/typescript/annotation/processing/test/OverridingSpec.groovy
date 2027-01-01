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

/**
 * A method that implements or overrides a method of another TypeScript type has a Java method that does so too, where
 * TypeScript is content with a signature Java takes for another method.
 */
class OverridingSpec extends AbstractTypeScriptTypeElementSpec {

    void "#what: Java calls the method through the type that declares it"() {
        given:
        String clause = declaration.contains("class S") ? "extends" : "implements"
        ApplicationContext context = buildContext("""
import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

export class A {
}

export class B extends A {
}

${declaration}

@Singleton
export class Impl ${clause} ${implemented} {
    ${method}
}

@Singleton
export class Holder {
    constructor(private readonly s: ${implemented}) {
    }

    is(other: object): boolean {
        return this.s === other;
    }
}
""")
        Class<?> declaring = context.classLoader.loadClass("app.S")
        def declared = declaring.methods.find { it.name == "give" }
        def bean = context.getBean(declaring)

        expect:
        declared.invoke(bean, arguments as Object[]) == result
        getBean(context, "app.Holder").is(bean)

        cleanup:
        context.close()

        where:
        what                          | declaration                                                                  | implemented  | method                                                                             | arguments  | result
        "a parameter of a variable"   | "export interface S<T> { give(value: T): string; }"                          | "S<int>"     | 'give(value: int): string { return "int " + value; }'                              | [3]        | "int 3"
        "a result of a variable"      | "export interface S<T> { give(): T; }"                                       | "S<int>"     | 'give(): int { return 3; }'                                                        | []         | 3
        "through another interface"   | "export interface S<T> { give(value: T): T; } interface N extends S<number> { }" | "N"      | 'give(value: number): number { return value + 0.5; }'                              | [1d]       | 1.5d
        "an abstract class"           | "export abstract class S<T> { abstract give(value: T): T; }"                 | "S<boolean>" | 'give(value: boolean): boolean { return !value; }'                                 | [true]     | false
        "a number returned"           | "export interface S { give(): number; }"                                     | "S"          | 'give(): int { return 3; }'                                                        | []         | 3d
        "a number taken"              | "export interface S { give(value: number): string; }"                        | "S"          | 'give(value: int): string { return "number " + value; }'                           | [2.5d]     | "number 2.5"
        "a number overridden"         | "export class S { give(): number { return 1; } }"                            | "S"          | 'give(): int { return 3; }'                                                        | []         | 3d
        "a number in a list"          | "export interface S { give(values: number[]): string; }"                     | "S"          | 'give(values: int[]): string { return "list " + values.length; }'                  | [[1d, 2d]] | "list 2"
        "what may be null"            | "export interface S { give(): int | null; }"                                 | "S"          | 'give(): int { return 3; }'                                                        | []         | 3
        "what may be left out"        | "export interface S { give(value: int): string; }"                           | "S"          | 'give(value?: int): string { return "optional " + value; }'                        | [4]        | "optional 4"
        "fewer parameters"            | "export interface S { give(value: string, other: string): string; }"         | "S"          | 'give(value: string): string { return "fewer " + value; }'                         | ["a", "b"] | "fewer a"
        "a parameter more"            | "export interface S { give(value: string): string; }"                        | "S"          | 'give(value: string, other = "default"): string { return value + " " + other; }'   | ["a"]      | "a default"
        "a union taken"               | "export interface S { give(value: string): string; }"                        | "S"          | 'give(value: string | int): string { return "union " + value; }'                   | ["a"]      | "union a"
        "a superclass taken"          | "export interface S { give(value: B | null): string; }"                      | "S"          | 'give(value: A | null): string { return "class " + value; }'                       | [null]     | "class null"
        "a value where nothing is"    | "export interface S { give(): void; }"                                       | "S"          | 'give(): string { return "ignored"; }'                                             | []         | null
        "a narrower result"           | "export interface S { give(): unknown; }"                                    | "S"          | 'give(): string { return "narrower"; }'                                            | []         | "narrower"
    }

    void "the Java method has the types of the method it overrides, and its own where they are narrower"() {
        given:
        Map<String, String> sources = buildStubSources("app", '''
import type { int } from "micronaut";

export interface Store<K, V> {
    find(key: K, limit: number): Promise<V | null>;
    all(): Iterable<V>;
    each<R>(visit: R): R;
}

export class Book {
}

export class Books implements Store<int, Book> {
    async find(key: int, limit: int): Promise<Book | null> {
        return null;
    }

    all(): Book[] {
        return [];
    }

    each<T>(visit: T): T {
        return visit;
    }

    own(key: int): int {
        return key;
    }
}
''')

        expect:
        sources["app.Books"].contains("CompletionStage<Book> find(Integer key, double limit)")
        sources["app.Books"].contains("List<Book> all()")
        sources["app.Books"].contains("<T> T each(T visit)")
        sources["app.Books"].contains("int own(int key)")
    }
}
