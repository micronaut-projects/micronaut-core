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
 * A Java class with members that name a type the class path does not have, as those of a library do that name a type
 * of a dependency it keeps to itself. Java compiles against such a class as long as nothing calls those members.
 */
class MissingJavaTypeSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SHELF = '''
package shelves;

import io.micronaut.context.annotation.Prototype;
import java.util.List;
import java.util.Map;

@Prototype
public class Shelf {
    private Label label;

    public Shelf() {
    }

    Shelf(Label label) {
        this.label = label;
    }

    public String name() {
        return "shelf";
    }

    public <T> T put(T value) {
        return value;
    }

    public List<Integer> sizes(List<Long> sizes) {
        return sizes.stream().map(Long::intValue).toList();
    }

    private static String put(Label label, int times) {
        return label.text().repeat(times);
    }

    private Label find(String name) {
        return label;
    }

    public Label label() {
        return label;
    }

    public List<Label> labels() {
        return List.of(label);
    }

    public void replace(Map<String, ? extends Label[]> labels) {
    }
}
'''

    private static final String LABEL = '''
package shelves;

public record Label(String text) {
}
'''

    void "a class is given a Java object with members that name a type the class path does not have"() {
        given:
        java(SHELF, LABEL)
        missingFromClassPath("shelves.Label")
        ApplicationContext context = buildContext('''\
import { Executable } from "java:io.micronaut.context.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Shelf } from "java:shelves";

@Singleton
export class Library {
    private given?: Shelf;

    constructor(private readonly shelf: Shelf) {
    }

    @Inject
    take(shelf: Shelf): void {
        this.given = shelf;
    }

    @Executable
    names(shelf: Shelf): string {
        return `${this.shelf.name()} ${this.given!.name()} ${shelf.put("a book")} ${this.shelf.sizes([1, 2]).get(1)}`;
    }
}
''', [:])
        def library = getBean(context, "app.Library")
        def shelf = getBean(context, "shelves.Shelf")

        expect: "the members of types that are there are called as ever, an overload of a private one among them"
        library.names(shelf) == "shelf shelf a book 2"

        cleanup:
        context?.close()
    }

    void "a class extends a Java class with members that name a type the class path does not have"() {
        given:
        java(SHELF, LABEL)
        missingFromClassPath("shelves.Label")
        ApplicationContext context = buildContext('''\
import { Singleton } from "java:jakarta.inject";
import { Shelf } from "java:shelves";

@Singleton
export class TopShelf extends Shelf {
    name(): string {
        return `top ${super.name()}`;
    }
}
''', [:])

        expect:
        getBean(context, "app.TopShelf").name() == "top shelf"

        cleanup:
        context?.close()
    }

    void "a build that needs the missing type names the member that mentions it"() {
        given:
        java(SHELF, LABEL)
        missingFromClassPath("shelves.Label")

        when:
        List<String> errors = buildErrors("app", '''\
import { ClassImport } from "java:io.micronaut.context.annotation";
import { Shelf } from "java:shelves";

@ClassImport({ classes: [Shelf] })
export class Imports {
}
''')

        then:
        !errors.empty
        errors.every { it.contains("A type that [shelves.Shelf ") && it.contains(": shelves.Label] mentions cannot be resolved") }
        errors.last().endsWith("Add the library that has it to the dependencies the sources are compiled with")
    }
}
