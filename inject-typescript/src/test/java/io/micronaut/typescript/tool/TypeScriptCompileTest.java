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
package io.micronaut.typescript.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The TypeScript sources that are kept beside the classes written for them, which a later compilation reads from
 * its class path.
 */
class TypeScriptCompileTest {

    @TempDir
    Path directory;

    @Test
    void theSourcesOfADirectoryOfClassesAndOfAJarAreFound() throws IOException {
        Path classes = directory.resolve("classes");
        write(classes.resolve(TypeScriptCompile.SOURCES + "shop/items.ts"), "export class Item {}");
        write(classes.resolve(TypeScriptCompile.SOURCES + "shop/types.d.ts"), "export interface Basket {}");
        write(classes.resolve("shop/Item.class"), "");
        write(classes.resolve("META-INF/micronaut/typescript/modules/shop/items.js"), "export class Item {}");
        Path jar = directory.resolve("library.jar");
        try (OutputStream file = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(file)) {
            entry(zip, TypeScriptCompile.SOURCES + "library/prices.ts", "export class Price {}");
            entry(zip, TypeScriptCompile.SOURCES + "shop/items.ts", "export class Other {}");
            entry(zip, "library/Price.class", "");
            entry(zip, "notes.ts", "export {}");
        }
        Path plain = directory.resolve("plain");
        write(plain.resolve("other/Thing.class"), "");

        List<String> warnings = new ArrayList<>();
        Map<String, String> found = TypeScriptCompile.compiledBefore(List.of(classes, jar, plain, directory.resolve("missing.jar")), "7.1.0", warnings);

        // each source by its path below the source directory, and of two with one path the first of the class path
        assertEquals(Map.of(
            "shop/items.ts", "export class Item {}",
            "shop/types.d.ts", "export interface Basket {}",
            "library/prices.ts", "export class Price {}"), found);
        assertEquals(List.of("classes and library.jar both have the TypeScript source shop/items.ts, and not the same: the one of classes is read, "
            + "which is first on the class path"), warnings);
    }

    @Test
    void aSourceThatTwoEntriesHaveAlikeIsNoWarning() throws IOException {
        Path first = directory.resolve("first");
        write(first.resolve(TypeScriptCompile.SOURCES + "shop/items.ts"), "export class Item {}");
        Path second = directory.resolve("second");
        write(second.resolve(TypeScriptCompile.SOURCES + "shop/items.ts"), "export class Item {}");

        List<String> warnings = new ArrayList<>();
        Map<String, String> found = TypeScriptCompile.compiledBefore(List.of(first, second), "7.1.0", warnings);

        assertEquals(Map.of("shop/items.ts", "export class Item {}"), found);
        assertEquals(List.of(), warnings);
    }

    @Test
    void anEntryCompiledWithAnotherReleaseOfTheCompilerIsNamed() throws IOException {
        Path classes = directory.resolve("classes");
        write(classes.resolve(TypeScriptCompile.SOURCES + "shop/items.ts"), "export class Item {}");
        write(classes.resolve(TypeScriptCompile.COMPILED_WITH), "typescript=7.0.2\n");
        Path jar = directory.resolve("library.jar");
        try (OutputStream file = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(file)) {
            entry(zip, TypeScriptCompile.SOURCES + "library/prices.ts", "export class Price {}");
            entry(zip, TypeScriptCompile.COMPILED_WITH, "typescript=7.1.0-beta\n");
        }
        Path unknown = directory.resolve("unknown");
        write(unknown.resolve(TypeScriptCompile.SOURCES + "other/things.ts"), "export class Thing {}");

        List<String> warnings = new ArrayList<>();
        TypeScriptCompile.compiledBefore(List.of(classes, jar, unknown), "7.1.3", warnings);

        // a patch of the same release reads the sources as they were compiled, and an entry that names no compiler
        // is not known to differ
        assertEquals(List.of("classes was compiled with TypeScript 7.0.2, and its TypeScript sources are read with TypeScript 7.1.3: a type they leave to "
            + "the compiler may be read as another one than its Java type was written for"), warnings);
    }

    private static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
