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

import io.micronaut.annotation.processing.PostponeToNextRoundException
import io.micronaut.annotation.processing.visitor.JavaClassElement
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery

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

    void "the members of a Java type are asked for without those that mention the missing type"() {
        given:
        java('''
package shelves;

import java.util.concurrent.CompletionStage;

public interface Racks {
    Rack<?> rack();

    Tag tag();

    class Rack<T extends Label> {
        public T first() {
            return null;
        }

        public String name() {
            return "rack";
        }
    }

    class Drawer {
        public <C extends Comparable<C>> C most(C one) {
            return one;
        }

        public <L extends Comparable<L> & Named<Label>> void add(L one) {
        }

        public String getName() {
            return "drawer";
        }

        public Label getLabel() {
            return null;
        }

        public Outer<Label>.Inner inner() {
            return null;
        }
    }

    interface Named<T> {
    }

    interface Later {
        CompletionStage<String> name();

        default Label label() {
            return null;
        }
    }

    interface Pending {
        CompletionStage<Label> label();
    }

    class Outer<T> {
        public class Inner {
        }
    }

    interface Both {
        String name();

        Label label();
    }

    record Tag(String text, Label label) {
        public String upper() {
            return text.toUpperCase();
        }
    }
}
''', LABEL)
        missingFromClassPath("shelves.Label")

        when:
        Map<String, Object> found = buildClassElement("app", '''\
import { Singleton } from "java:jakarta.inject";
import type { Racks } from "java:shelves";

@Singleton
export class Library {
    constructor(private readonly racks: Racks) {
    }
}
''', "Library") { ClassElement element ->
            JavaClassElement racks = element.primaryConstructor.get().parameters[0].type
            Map<String, JavaClassElement> types = racks.getResolvedEnclosedElements(ElementQuery.of(ClassElement)).collectEntries { [it.name.substring(it.name.lastIndexOf('$') + 1), it] }
            Closure<List<String>> names = { String type, ElementQuery query -> types[type].getResolvedEnclosedElements(query)*.name.sort() }
            Closure<Boolean> postponed = { String type ->
                try {
                    names(type, ElementQuery.ALL_METHODS.onlyAbstract())
                    return false
                } catch (PostponeToNextRoundException ignored) {
                    return true
                }
            }
            return [
                racks: racks.getResolvedEnclosedElements(ElementQuery.ALL_METHODS)*.name,
                rack: names("Rack", ElementQuery.ALL_METHODS),
                drawer: names("Drawer", ElementQuery.ALL_METHODS),
                drawerBesideProperties: names("Drawer", ElementQuery.ALL_METHODS.excludePropertyElements()),
                tagBesideProperties: names("Tag", ElementQuery.ALL_METHODS.onlyInstance().excludePropertyElements()),
                laterAbstract: names("Later", ElementQuery.ALL_METHODS.onlyAbstract()),
                both: names("Both", ElementQuery.ALL_METHODS),
                bothPostponed: postponed("Both"),
                pendingPostponed: postponed("Pending")
            ]
        }

        then: "a type is named whose variable is bounded by the missing type"
        found.racks == ["tag"]

        and: "a variable of the type or of the method is bounded by the missing type, or by a type of it"
        found.rack == ["name"]
        found.drawer == ["getName", "most"]

        and: "properties that mention it are no reason to stop"
        found.drawerBesideProperties == ["most"]
        found.tagBesideProperties.contains("upper")
        !found.tagBesideProperties.contains("text")

        and: "an abstract method is not left out of the abstract ones, which a functional interface has one of"
        found.laterAbstract == ["name"]
        found.both == ["name"]
        found.bothPostponed
        found.pendingPostponed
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
