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
package io.micronaut.typescript.processing;

import org.junit.jupiter.api.Test;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JavaNamesTest {

    @Test
    void aNameJavaHasIsKept() {
        for (String name : List.of("name", "_name", "to_be_done", "_24_id", "is_x", "_x", "x24_", "größe")) {
            assertEquals(name, TypeScriptStubs.javaName(name));
        }
    }

    @Test
    void aCharacterJavaDoesNotHaveIsWrittenAsItsCode() {
        assertEquals("_x24_id", TypeScriptStubs.javaName("$id"));
        assertEquals("event_x2d_type", TypeScriptStubs.javaName("event-type"));
        assertEquals("_x31_st", TypeScriptStubs.javaName("1st"));
        assertEquals("native_", TypeScriptStubs.javaName("native"));
        // Java has these in a name, where it ignores them
        assertEquals("a_x200c_b", TypeScriptStubs.javaName("a\u200Cb"));
        assertEquals("a_xad_b", TypeScriptStubs.javaName("a\u00ADb"));
    }

    @Test
    void noTwoNamesAreTheSameInJava() {
        // every name of up to six of the parts that codes and words of Java are made of
        List<String> names = new ArrayList<>(List.of(""));
        for (int from = 0, length = 1; length <= 6; length++) {
            int to = names.size();
            for (; from < to; from++) {
                for (String part : List.of("_", "x", "24", "5f", "$", "int", "\u200C")) {
                    names.add(names.get(from) + part);
                }
            }
        }
        Map<String, String> written = new HashMap<>();
        for (String name : names) {
            String java = TypeScriptStubs.javaName(name);
            assertTrue(SourceVersion.isName(java) && java.chars().noneMatch(c -> c == '$' || Character.isIdentifierIgnorable(c)), () -> name + " is " + java);
            assertNull(written.put(java, name), () -> name + " is " + java + " as another is");
        }
    }
}
