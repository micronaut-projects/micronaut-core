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
 * Turns a type as the compiler prints it into the annotation that is written into a source.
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
    void whatCannotBeWrittenBackIsLeftOut() {
        assertNull(InferredTypes.annotation("{ a: string; ... 12 more ...; z: number; }", false));
        assertNull(InferredTypes.annotation("() => { a: string; ... 12 more ...; z: number; }", true));
        assertNull(InferredTypes.annotation("{ (a: string): number; (a: number): string; }", true));
        assertNull(InferredTypes.annotation("Map<string, ...>", false));
        assertNull(InferredTypes.annotation("{ a: string; b: /*elided*/ any; }", false));
        assertNull(InferredTypes.annotation("", false));
    }
}
