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
package io.micronaut.typescript.typings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The documentation of each overload of a method is kept apart, so that the declarations give each its own (BL27).
 */
class JavadocReaderTest {

    @TempDir
    Path sources;

    @Test
    void eachOverloadIsKeptByItsParameterTypesAndByTheirNumber() throws IOException {
        Path file = sources.resolve("shop/Finder.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
            package shop;

            import java.util.List;
            import java.util.Map;

            /** Finds items. */
            public interface Finder<T> {
                /** Finds every item. */
                List<T> find();

                /**
                 * Finds an item by its name.
                 *
                 * @param name The name
                 * @return The item
                 */
                T find(String name);

                /** Finds an item by its number. */
                T find(int number);

                /** Finds the items of the names, and more. */
                List<T> find(List<String> names, @Deprecated String... more);

                /** Finds the items of a map. */
                List<T> find(Map.Entry<String, List<Integer>> entry, int[][] grid);

                /** Finds the item that is like one. */
                T like(T example);
            }
            """);

        Map<String, String> finder = JavadocReader.read(List.of(sources), name -> true).get("shop.Finder");

        assertEquals("Finds items.", finder.get(""));
        assertEquals("Finds every item.", finder.get(JavadocReader.signatureKey("find", List.of())));
        assertEquals("Finds an item by its name.", finder.get(JavadocReader.signatureKey("find", List.of("String"))));
        assertEquals("Finds an item by its number.", finder.get(JavadocReader.signatureKey("find", List.of("int"))));
        // erased, with the simple name, and a variable number of arguments as an array
        assertEquals("Finds the items of the names, and more.", finder.get(JavadocReader.signatureKey("find", List.of("List", "String[]"))));
        assertEquals("Finds the items of a map.", finder.get(JavadocReader.signatureKey("find", List.of("Entry", "int[][]"))));
        // by the number of parameters, the first of that number
        assertEquals("Finds every item.", finder.get(JavadocReader.arityKey("find", 0)));
        assertEquals("Finds an item by its name.", finder.get(JavadocReader.arityKey("find", 1)));
        // a type variable, which the class file erases to its bound, is found by the number
        assertEquals("Finds the item that is like one.", finder.get(JavadocReader.arityKey("like", 1)));
        // and by the name, the first overload, as before
        assertEquals("Finds every item.", finder.get("find"));
    }
}
