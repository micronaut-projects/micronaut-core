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

        Map<String, String> found = TypeScriptCompile.compiledBefore(List.of(classes, jar, plain, directory.resolve("missing.jar")));

        // each source by its path below the source directory, and of two with one path the first of the class path
        assertEquals(Map.of(
            "shop/items.ts", "export class Item {}",
            "shop/types.d.ts", "export interface Basket {}",
            "library/prices.ts", "export class Price {}"), found);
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
