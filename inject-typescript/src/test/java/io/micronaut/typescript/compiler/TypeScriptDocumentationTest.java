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
package io.micronaut.typescript.compiler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Reads the text of documentation comments.
 */
class TypeScriptDocumentationTest {

    private static final String COMMENT = """
        /**
         * Finds a book.
         *
         *   Indented text is kept.
         *
         * @param id The number of the book
         * @param {string} language - What it is
         *   written in
         * @param ids Several of them
         * @returns The book, or nothing
         */""";

    @Test
    void theCommentsWrittenBeforeItAreNoneOfIt() {
        assertEquals("/** A book. */", TypeScriptDocumentation.written("""

            // the license /** of the file */
            /* tag::book[] */
            /** Of another. */
            // tag::book[]
            /** A book. */"""));
        assertEquals("/** A book. // not a comment */", TypeScriptDocumentation.written(" /** A book. // not a comment */"));
        assertEquals("/** */", TypeScriptDocumentation.written("/** */"));
        assertEquals("", TypeScriptDocumentation.written(""));
    }

    @Test
    void theTextOfACommentIsWhatIsBetweenItsMarkers() {
        assertEquals("One line.", TypeScriptDocumentation.clean("/** One line. */"));
        assertEquals("", TypeScriptDocumentation.clean("/** */"));
        assertEquals("""
            Finds a book.

              Indented text is kept.

            @param id The number of the book
            @param language What it is
              written in
            @param ids Several of them
            @return The book, or nothing""", TypeScriptDocumentation.clean(COMMENT));
    }

    @Test
    void theDescriptionEndsWhereTheTagsStart() {
        String text = TypeScriptDocumentation.clean(COMMENT);

        assertEquals("Finds a book.\n\n  Indented text is kept.", TypeScriptDocumentation.description(text));
        assertEquals("", TypeScriptDocumentation.description("@since 1.0"));
    }

    @Test
    void aParameterHasWhatItsTagSays() {
        String text = TypeScriptDocumentation.clean(COMMENT);

        assertEquals("The number of the book", TypeScriptDocumentation.parameter(text, "id"));
        assertEquals("What it is\n  written in", TypeScriptDocumentation.parameter(text, "language"));
        assertEquals("Several of them", TypeScriptDocumentation.parameter(text, "ids"));
        assertNull(TypeScriptDocumentation.parameter(text, "missing"));
        assertNull(TypeScriptDocumentation.parameter("@param id", "id"));
    }
}
