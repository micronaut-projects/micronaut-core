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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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
        assertEquals("Finds an item by its name.\n@param name The name\n@returns The item", finder.get(JavadocReader.signatureKey("find", List.of("String"))));
        assertEquals("Finds an item by its number.", finder.get(JavadocReader.signatureKey("find", List.of("int"))));
        // erased, with the simple name, and a variable number of arguments as an array
        assertEquals("Finds the items of the names, and more.", finder.get(JavadocReader.signatureKey("find", List.of("List", "String[]"))));
        assertEquals("Finds the items of a map.", finder.get(JavadocReader.signatureKey("find", List.of("Entry", "int[][]"))));
        // by the number of parameters, the first of that number
        assertEquals("Finds every item.", finder.get(JavadocReader.arityKey("find", 0)));
        assertEquals("Finds an item by its name.\n@param name The name\n@returns The item", finder.get(JavadocReader.arityKey("find", 1)));
        // a type variable, which the class file erases to its bound, is found by the number
        assertEquals("Finds the item that is like one.", finder.get(JavadocReader.arityKey("like", 1)));
        // and by the name, the first overload, as before
        assertEquals("Finds every item.", finder.get("find"));
    }

    @Test
    void theSourcesOfAJarAreReadAsThoseOfADirectoryAre() throws IOException {
        Path jar = sources.resolve("shop-1.0-sources.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("shop/Shelf.java"));
            zip.write("""
                package shop;

                /** Holds books. */
                public class Shelf {
                    /** How many books it holds. */
                    public int size() {
                        return 0;
                    }
                }
                """.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("other/Left.java"));
            zip.write("package other;\n/** Is left out. */\npublic class Left {\n}\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        // what is no archive, and what is not there, has no sources
        Path notes = Files.writeString(sources.resolve("notes.txt"), "no archive");

        Map<String, Map<String, String>> read = JavadocReader.read(List.of(jar, notes, sources.resolve("missing.jar")), name -> name.equals("shop"));

        assertEquals("Holds books.", read.get("shop.Shelf").get(""));
        assertEquals("How many books it holds.", read.get("shop.Shelf").get("size"));
        assertEquals(1, read.size());
    }

    @Test
    void theTagsAnEditorShowsAreKeptAndCodeKeepsItsBrackets() {
        assertEquals("Reads a List<String> of names, a Map<K, V> of values as well.\n@param names The names\n@returns The count\n@deprecated Use #count instead",
            JavadocReader.describe("Reads a {@code List<String>} of names, a {@literal Map<K, V>} of <b>values</b>\n as well.\n\n@param <T> The type\n@param names The\n   names\n"
                + "@return The count\n@since 1.0\n@throws IllegalStateException never\n@deprecated Use {@link #count} instead"));
        assertEquals("A List<String> is a List<String>.", JavadocReader.describe("A List&lt;String&gt; is a {@code List<String>}."));
        assertEquals("@returns The item", JavadocReader.describe("@return The item"));
    }

    @Test
    void eachFormOfADocumentedFunctionWithTagsHasItsDocumentation() {
        String declared = """
                /**
                 * Marks a controller.
                 * @deprecated Use another
                 */
                export function Controller(value: string): ClassDecorator;
                export function Controller(members?: { value?: string }): ClassDecorator;
            """;

        assertEquals("""
                /**
                 * Marks a controller.
                 * @deprecated Use another
                 */
                export function Controller(value: string): ClassDecorator;
                /**
                 * Marks a controller.
                 * @deprecated Use another
                 */
                export function Controller(members?: { value?: string }): ClassDecorator;
            """, JavadocReader.overloads(declared));
    }

    @Test
    void eachFormOfADocumentedFunctionHasItsDocumentation() {
        String declared = """
                /** Marks a controller. */
                export function Controller<T extends Function>(target: T): void;
                export function Controller(value: string): ClassDecorator;
                export function Controller(members?: { value?: string }): ClassDecorator;
                export function Get(value: string): MethodDecorator;
                /** Holds books. */
                export class Shelf {
                }
            """;

        assertEquals("""
                /** Marks a controller. */
                export function Controller<T extends Function>(target: T): void;
                /** Marks a controller. */
                export function Controller(value: string): ClassDecorator;
                /** Marks a controller. */
                export function Controller(members?: { value?: string }): ClassDecorator;
                export function Get(value: string): MethodDecorator;
                /** Holds books. */
                export class Shelf {
                }
            """, JavadocReader.overloads(declared));
    }
}
