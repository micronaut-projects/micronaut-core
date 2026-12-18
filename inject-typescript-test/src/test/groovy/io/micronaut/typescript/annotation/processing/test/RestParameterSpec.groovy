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
 * A method with a rest parameter, which Java calls with a list, or with the array of the Java method it implements.
 */
class RestParameterSpec extends AbstractTypeScriptTypeElementSpec {

    void "a rest parameter is given what the list or the array of Java holds"() {
        given:
        java('''
package beside;

public interface Joiner {
    String join(String separator, String... parts);

    int sum(int... numbers);
}
''')
        ApplicationContext context = buildContext('''
import { Joiner } from "java:beside";
import { Bean, Executable, Factory } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }

    describe(...words: string[]): string {
        return `${this.title} ${words.join(" ")}`;
    }
}

export interface Part {
    name(): string;
}

@Singleton
export class First implements Part {
    name(): string {
        return "first";
    }
}

@Singleton
export class Second implements Part {
    name(): string {
        return "second";
    }
}

@Singleton
export class Names implements Joiner {
    private injected = 0;

    @Inject
    set(...parts: Part[]): void {
        this.injected = parts.length;
    }

    join(separator: string, ...parts: string[]): string {
        return parts.join(separator);
    }

    sum(...numbers: int[]): int {
        return numbers.reduce((sum, number) => sum + number, 0);
    }

    @Executable
    count(first: string, ...others: string[]): int {
        return others.length;
    }

    titles(...books: Book[]): string {
        return books.map(book => `${book.title} ${book instanceof Book}`).join();
    }

    async later(...names: string[]): Promise<string> {
        return names.join();
    }

    total(): int {
        return this.injected;
    }

    static joined(...names: string[]): string {
        return names.join("+");
    }
}

export class Shelf {
    constructor(readonly names: string) {
    }

    all(): string {
        return this.names;
    }
}

@Factory
export class Shelves {
    @Bean
    shelf(...parts: Part[]): Shelf {
        return new Shelf(parts.map(part => part.name()).sort().join());
    }
}
''')
        def names = getBean(context, "app.Names")
        def book = context.classLoader.loadClass("app.Book")

        expect: "the array of a Java method"
        names.join("-", "a", "b", "c") == "a-b-c"
        names.join("-") == ""
        names.sum(1, 2, 3) == 6

        and: "a list"
        names.count("a", ["b", "c"]) == 2
        names.count("a", []) == 0
        getBeanDefinition(context, "app.Names").getRequiredMethod("count", String, List).invoke(names, "a", ["b"]) == 1

        and: "data, a promise, a static method, and a method of data"
        names.titles([book.newInstance("Dune"), book.newInstance("Emma")]) == "Dune true,Emma true"
        names.later(["x", "y"]).toCompletableFuture().get() == "x,y"
        context.classLoader.loadClass("app.Names").joined(["x", "y"]) == "x+y"
        book.newInstance("Dune").describe(["is", "long"]) == "Dune is long"

        and: "beans that are injected"
        names.total() == 2
        getBean(context, "app.Shelf").all() == "first,second"

        cleanup:
        context?.close()
    }
}
