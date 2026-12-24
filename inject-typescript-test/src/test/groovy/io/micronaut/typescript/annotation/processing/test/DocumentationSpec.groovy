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
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.EnumElement

/**
 * The documentation comments of a TypeScript source, as {@code Element.getDocumentation()} gives them: what the tools
 * that write an OpenAPI document or a JSON schema describe a type, an operation and a parameter with.
 */
class DocumentationSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String SOURCE = '''\
import { Controller, Get } from "java:io.micronaut.http.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

/**
 * A book of the library.
 *
 * It has a `title`.
 */
@Introspected
export class Book {
    /** The title, as printed. */
    title: string = "";

    // not a documentation comment
    shelf: string = "";

    /**
     * @param pages How many pages it has
     * @param isbn - The number of the book,
     *   on two lines
     */
    constructor(readonly pages: int, /** Thirteen digits. */ readonly isbn: string, readonly year: int) {
    }
}

// tag::controller[]
/* the routes of the library */
/**
 * Serves books.
 * @since 1.0
 */
@Controller("/books")
export class BookController {
    /**
     * Finds a book.
     *
     * @param id The number of the book
     * @param {string} language - What it is written in
     * @returns The book, or nothing
     * @deprecated Use the other one
     */
    @Get("/{id}")
    show(id: int, language: string, edition: int): Book | null {
        return null;
    }

    plain(): void {
    }
}

/** A shape. */
export interface Shape {
    /** Its sides. */
    sides: int;
}

export interface Canvas {
    draw(shape: Shape): void;
}
'''

    void "a class, a method and its parameters have the documentation their comments give them"() {
        given:
        def read = buildClassElement("app", SOURCE, "BookController") { ClassElement controller ->
            def show = controller.getEnclosedElements(ElementQuery.ALL_METHODS.named("show"))[0]
            def plain = controller.getEnclosedElements(ElementQuery.ALL_METHODS.named("plain"))[0]
            [
                type           : controller.documentation.orElse(null),
                typeDescription: controller.getDocumentation(true).orElse(null),
                show           : show.documentation.orElse(null),
                showDescription: show.getDocumentation(true).orElse(null),
                parameters     : show.parameters.collect { it.documentation.orElse(null) },
                plain          : plain.documentation.orElse(null),
            ]
        }

        expect: "the text of the comment, with its tags as Javadoc writes them"
        read.type == "Serves books.\n@since 1.0"
        read.typeDescription == "Serves books."
        read.show == "Finds a book.\n\n@param id The number of the book\n@param language What it is written in\n@return The book, or nothing\n@deprecated Use the other one"
        read.showDescription == "Finds a book."

        and: "a parameter has what its tag says, without the type and the hyphen some write"
        read.parameters == ["The number of the book", "What it is written in", null]

        and: "a method without a comment has none"
        read.plain == null
    }

    void "the properties of a data class and of a shape have the documentation of their fields and constructor parameters"() {
        given:
        def book = buildClassElement("app", SOURCE, "Book") { ClassElement type ->
            [
                type       : type.documentation.orElse(null),
                description: type.getDocumentation(true).orElse(null),
                ofProperties: type.beanProperties.collectEntries { [it.name, it.documentation.orElse(null)] },
                constructor: type.primaryConstructor.get().parameters.collect { it.documentation.orElse(null) },
            ]
        }
        def shape = buildClassElement("app", SOURCE, "Shape") { ClassElement type ->
            [type: type.documentation.orElse(null), sides: type.beanProperties.find { it.name == "sides" }.documentation.orElse(null)]
        }

        expect:
        book.type == "A book of the library.\n\nIt has a `title`."
        book.description == book.type

        and: "a field by its comment, a constructor parameter by its own comment or by the tag of the constructor"
        book.ofProperties == [title: "The title, as printed.", shelf: null, pages: "How many pages it has", isbn: "Thirteen digits.", year: null]
        book.constructor == ["How many pages it has", "Thirteen digits.", null]

        and: "a shape and its property"
        shape == [type: "A shape.", sides: "Its sides."]
    }

    void "a property that an accessor reads has the documentation of the accessor"() {
        given:
        def documented = buildClassElement("app", '''\
import { Introspected } from "java:io.micronaut.core.annotation";
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";

@Introspected
export class Book {
    constructor(readonly title: string) {
    }

    /** The title, as a shelf shows it. */
    @JsonProperty("loud")
    get loud(): string {
        return this.title.toUpperCase();
    }
}
''', "Book") { ClassElement type ->
            def loud = type.beanProperties.find { it.name == "loud" }
            [loud.documentation.orElse(null), loud.getDocumentation(true).orElse(null)]
        }

        expect:
        documented == ["The title, as a shelf shows it.", "The title, as a shelf shows it."]
    }

    void "a member of an enum has the documentation of its comment"() {
        given:
        def read = buildClassElement("app", '''\
/** What a book is about. */
export enum Genre {
    /** Made up. */
    FICTION = "fiction",
    /**
     * True, or meant to be.
     * @since 1.1
     */
    HISTORY = "history",
    POETRY = "poetry"
}
''', "Genre") { ClassElement genre ->
            def members = ((EnumElement) genre).elements().collectEntries { [(it.name): it.documentation.orElse(null)] }
            [type: genre.documentation.orElse(null), members: members, described: ((EnumElement) genre).elements()[1].getDocumentation(true).orElse(null)]
        }

        expect:
        read.type == "What a book is about."
        read.members == [FICTION: "Made up.", HISTORY: "True, or meant to be.\n@since 1.1", POETRY: null]
        read.described == "True, or meant to be."
    }

    void "the tags of TSDoc are those of Javadoc"() {
        expect:
        buildClassElement("app", '''\
import { Introspected } from "java:io.micronaut.core.annotation";

/**
 * A shelf of {@link Book | books}, sorted by {@link Book.title}, see {@linkcode Shelf.find}.
 * {@link https://example.com/shelves | The page} or {@link https://example.com}, and {@linkplain Book the book}.
 *
 * @typeParam T - What it holds
 * @param {string} [name=main] - The name
 * @returns {T} What was found
 */
@Introspected
export class Shelf<T> {
    items: T[] = [];
}
''', "Shelf") { it.documentation.orElse(null) } == '''\
A shelf of {@link Book books}, sorted by {@link Book#title}, see {@link Shelf#find}.
<a href="https://example.com/shelves">The page</a> or <a href="https://example.com">https://example.com</a>, and {@linkplain Book the book}.

@param <T> What it holds
@param name The name
@return What was found'''
    }
}
