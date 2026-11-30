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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Turns a type as the compiler prints it into the annotation that is written into a source, and reads what else the
 * compiler prints and writes.
 */
class InferredTypesTest {

    @Test
    void theTypeOfAFieldIsWrittenAsItIsPrinted() {
        assertEquals("string[]", InferredTypes.annotation("string[]", false));
        assertEquals("Map<string, Book>", InferredTypes.annotation("Map<string, Book>", false));
        assertEquals("(e: Event) => void", InferredTypes.annotation("(e: Event) => void", false));
        assertEquals("import(\"./books\").Book", InferredTypes.annotation("import(\"./books\").Book", false));
        assertEquals("(...rest: string[]) => void", InferredTypes.annotation("(...rest: string[]) => void", false));
        assertEquals("[first: string, ...string[]]", InferredTypes.annotation("[first: string, ...string[]]", false));
    }

    @Test
    void whatAMethodReturnsIsReadFromTheTypeOfTheFunction() {
        assertEquals("Book", InferredTypes.annotation("() => Book", true));
        assertEquals("Promise<Book | null>", InferredTypes.annotation("(title: string) => Promise<Book | null>", true));
        assertEquals("void", InferredTypes.annotation("(done: (error: Error) => void, ...rest: string[]) => void", true));
        assertEquals("T[]", InferredTypes.annotation("<T extends (value: string) => number>(items: T[]) => T[]", true));
        assertEquals("{ title: string; pages: number; }", InferredTypes.annotation("() => { title: string; pages: number; }", true));
    }

    @Test
    void aLiteralTypeHoldsNoBracketAndATypeIsWrittenOnOneLine() {
        assertEquals("\"a)b\" | \"...\"", InferredTypes.annotation("() => \"a)b\" | \"...\"", true));
        assertEquals("{ note: \"/* not elided */\"; }", InferredTypes.annotation("{ note: \"/* not elided */\"; }", false));
        assertEquals("{ title: string; pages: number; }", InferredTypes.annotation("{\n    title: string;\n    pages: number;\n}", false));
        assertEquals("`a(${string}`", InferredTypes.annotation("`a(${string}`", false));
    }

    @Test
    void aPublisherOfOneResultIsTheTypeAndNotWhatHoldsIt() {
        assertTrue(SinglePublisherAwaits.isSingle("JavaSinglePublisher<Book>"));
        assertTrue(SinglePublisherAwaits.isSingle("JavaSinglePublisher<Book | null> | null"));
        assertTrue(SinglePublisherAwaits.isSingle("import(\"micronaut\").JavaSinglePublisher<Book>"));
        assertFalse(SinglePublisherAwaits.isSingle("Promise<JavaSinglePublisher<Book>>"));
        assertFalse(SinglePublisherAwaits.isSingle("(value: JavaSinglePublisher<Book>) => void"));
        assertFalse(SinglePublisherAwaits.isSingle("JavaSinglePublisherOfMine"));
    }

    @Test
    void aTableOfSourceLinesSkipsWhatIsNoSegment() {
        assertEquals("app/books.ts\n0:1\n", SourceLines.table("{\"mappings\": \"!!,AAAA\"}", "app/books.ts"));
    }

    @Test
    void aDirectoryBesideTheSourceDirectoryWhoseNameStartsWithItsNameHasNoLogger() {
        assertNull(ModuleConsoles.logger("/work/srcx/app/books.ts", "/work/src"));
        assertEquals("app.books", ModuleConsoles.logger("/work/src/app/books.ts", "/work/src"));
    }

    @Test
    void whatCannotBeWrittenBackIsLeftOut() {
        assertNull(InferredTypes.annotation("{ a: string; ... 12 more ...; z: number; }", false));
        assertNull(InferredTypes.annotation("() => { a: string; ... 12 more ...; z: number; }", true));
        assertNull(InferredTypes.annotation("{ (a: string): number; (a: number): string; }", true));
        assertNull(InferredTypes.annotation("Map<string, ...>", false));
        assertNull(InferredTypes.annotation("{ a: string; b: /*elided*/ any; }", false));
        assertNull(InferredTypes.annotation("", false));
    }
}
