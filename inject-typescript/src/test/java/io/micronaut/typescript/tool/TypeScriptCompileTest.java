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

import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModelFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What is kept beside the classes of the TypeScript sources they were written for, which a later compilation reads
 * from its class path: the declarations of each source, and the model of all of them.
 */
class TypeScriptCompileTest {

    @TempDir
    Path directory;

    @Test
    void theVersionOfVitestIsReadFromItsDescription() throws IOException {
        write(directory.resolve("vitest/package.json"), """
            { "name": "vitest", "type": "module", "version": "5.1.0", "engines": { "node": ">=22" } }
            """);

        assertEquals("5.1.0", TypeScriptCompile.vitestVersion(directory.resolve("vitest")));
        assertEquals(null, TypeScriptCompile.vitestVersion(directory.resolve("other")));
    }

    @Test
    void theDeclarationsOfADirectoryOfClassesAndOfAJarAreFound() throws IOException {
        Path classes = directory.resolve("classes");
        write(classes.resolve(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"), "export declare class Item {}");
        write(classes.resolve(TypeScriptCompile.DECLARATIONS + "shop/types.d.ts"), "export interface Basket {}");
        write(classes.resolve(TypeScriptCompile.MODEL), TypeScriptModelFile.write(model("classes", "shop/items.ts", "shop/types.d.ts")));
        write(classes.resolve("shop/Item.class"), "");
        write(classes.resolve("META-INF/micronaut/typescript/modules/shop/items.js"), "export class Item {}");
        Path jar = directory.resolve("library.jar");
        try (OutputStream file = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(file)) {
            entry(zip, TypeScriptCompile.DECLARATIONS + "library/prices.d.ts", "export declare class Price {}");
            entry(zip, TypeScriptCompile.DECLARATIONS + "shop/items.d.ts", "export declare class Other {}");
            entry(zip, TypeScriptCompile.MODEL, TypeScriptModelFile.write(model("jar", "library/prices.ts", "shop/items.ts")));
            entry(zip, "library/Price.class", "");
            entry(zip, "notes.ts", "export {}");
        }
        Path plain = directory.resolve("plain");
        write(plain.resolve("other/Thing.class"), "");

        List<String> warnings = new ArrayList<>();
        TypeScriptCompile.Library found = TypeScriptCompile.compiledBefore(List.of(classes, jar, plain, directory.resolve("missing.jar")), warnings);

        // each by the path it is imported by, and of two with one path the first of the class path
        assertEquals(Map.of(
            "shop/items.d.ts", "export declare class Item {}",
            "shop/types.d.ts", "export interface Basket {}",
            "library/prices.d.ts", "export declare class Price {}"), found.declarations());
        assertEquals(List.of("classes and library.jar both have the TypeScript declarations shop/items.d.ts, and not the same: those of classes are read, "
            + "which is first on the class path"), warnings);

        // the model of a source by the path of its declarations, and its file is the source
        assertEquals(Set.of("shop/items.d.ts", "shop/types.d.ts", "library/prices.d.ts"), found.model().keySet());
        assertEquals("shop/items.ts", found.model().get("shop/items.d.ts").fileName());
        assertEquals("classes", found.model().get("shop/items.d.ts").packageName());
        assertEquals("shop/types.d.ts", found.model().get("shop/types.d.ts").fileName());
    }

    @Test
    void declarationsThatTwoEntriesHaveAlikeAreNoWarning() throws IOException {
        Path first = directory.resolve("first");
        write(first.resolve(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"), "export declare class Item {}");
        write(first.resolve(TypeScriptCompile.MODEL), TypeScriptModelFile.write(model("first", "shop/items.ts")));
        Path second = directory.resolve("second");
        write(second.resolve(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"), "export declare class Item {}");
        write(second.resolve(TypeScriptCompile.MODEL), TypeScriptModelFile.write(model("second", "shop/items.ts")));

        List<String> warnings = new ArrayList<>();
        TypeScriptCompile.Library found = TypeScriptCompile.compiledBefore(List.of(first, second), warnings);

        assertEquals(Map.of("shop/items.d.ts", "export declare class Item {}"), found.declarations());
        assertEquals("first", found.model().get("shop/items.d.ts").packageName());
        assertEquals(List.of(), warnings);
    }

    @Test
    void anEntryWithoutAModelThisBuildReadsIsNamed() throws IOException {
        Path none = directory.resolve("none");
        write(none.resolve(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"), "export declare class Item {}");
        Path other = directory.resolve("other");
        write(other.resolve(TypeScriptCompile.DECLARATIONS + "library/prices.d.ts"), "export declare class Price {}");
        write(other.resolve(TypeScriptCompile.MODEL), "{\"version\": 99, \"modules\": [{\"file\": \"library/prices.ts\"}]}");

        List<String> warnings = new ArrayList<>();
        TypeScriptCompile.Library found = TypeScriptCompile.compiledBefore(List.of(none, other), warnings);

        assertEquals(Set.of("shop/items.d.ts", "library/prices.d.ts"), found.declarations().keySet());
        assertEquals(Map.of(), found.model());
        assertEquals(2, warnings.size());
        assertEquals("none keeps the declarations of its TypeScript sources without a model of them that this build reads. Its types are read from the "
            + "declarations, which do not say what is data, a bean or an annotation. Compile it with this release of Micronaut", warnings.get(0));
    }

    @Test
    void aJavaTypeThatTwoEntriesHaveUnlikeIsNamed() throws IOException {
        Path first = directory.resolve("first");
        write(first.resolve(TypeScriptCompile.DECLARATIONS + "lines/lines.d.ts"), "export declare class Lines {}");
        write(first.resolve(TypeScriptCompile.MODEL), TypeScriptModelFile.write(model("first", "lines/lines.ts")));
        write(first.resolve("geometry/Point.class"), "one");
        write(first.resolve("geometry/Size.class"), "same");
        Path second = directory.resolve("second.jar");
        try (OutputStream file = Files.newOutputStream(second); ZipOutputStream zip = new ZipOutputStream(file)) {
            entry(zip, TypeScriptCompile.DECLARATIONS + "circles/circles.d.ts", "export declare class Circles {}");
            entry(zip, TypeScriptCompile.MODEL, TypeScriptModelFile.write(model("second", "circles/circles.ts")));
            entry(zip, "geometry/Point.class", "another");
            entry(zip, "geometry/Size.class", "same");
        }
        // a jar that is no library written in TypeScript is not looked at
        Path plain = directory.resolve("plain.jar");
        try (OutputStream file = Files.newOutputStream(plain); ZipOutputStream zip = new ZipOutputStream(file)) {
            entry(zip, "geometry/Point.class", "a third");
        }

        List<String> warnings = new ArrayList<>();
        TypeScriptCompile.compiledBefore(List.of(first, second, plain), warnings);

        assertEquals(List.of("first and second.jar both have the Java type geometry.Point, and not the same: the one of first is loaded, which is first on "
            + "the class path. Compile both with one release of Micronaut"), warnings);
    }

    // A model of sources without types, each in a package that says which entry the model is of
    private static Map<String, TypeScriptModel.Module> model(String packageName, String... sources) {
        Map<String, TypeScriptModel.Module> model = new LinkedHashMap<>();
        for (String source : sources) {
            model.put(source, new TypeScriptModel.Module(source, packageName, List.of(), List.of(), List.of(), Map.of(), Map.of(), Map.of()));
        }
        return model;
    }

    @Test
    void aMessageOfTheCompilerNamesTheFileOfTheSourceDirectory() throws IOException {
        Path project = directory.resolve("work");
        Path main = directory.resolve("main");
        Path more = directory.resolve("more");
        write(main.resolve("shop/items.ts"), "export class Item {}");
        write(more.resolve("shop/prices.ts"), "export class Price {}");
        String items = main.resolve("shop/items.ts").toAbsolutePath().normalize().toString();
        String prices = more.resolve("shop/prices.ts").toAbsolutePath().normalize().toString();
        List<Path> sources = List.of(main, more);

        // relative to the project, as the compiler writes a diagnostic, with the position
        assertEquals(items + "(3,5): TS2339: Property 'x' does not exist on type 'Item'.",
            TypeScriptCompile.located("src/shop/items.ts(3,5): TS2339: Property 'x' does not exist on type 'Item'.", project, sources));
        // absolute, as the build writes what it refuses, in the second directory
        assertEquals(prices + ": the annotation Audit is refused",
            TypeScriptCompile.located(project.resolve("src/shop/prices.ts") + ": the annotation Audit is refused", project, sources));
        // a source no directory has, such as one of a library, and a message that names none, are left as they are
        assertEquals("src/library/tax.ts(1,1): TS1005: ';' expected.",
            TypeScriptCompile.located("src/library/tax.ts(1,1): TS1005: ';' expected.", project, sources));
        assertEquals("The compiler opened no project", TypeScriptCompile.located("The compiler opened no project", project, sources));
    }

    @Test
    void theConfigurationOfAnEditorNamesTheSourcesTheDeclarationsAndTheLibrary() throws IOException {
        Path project = Files.createDirectories(directory.resolve("work"));
        Path sources = Files.createDirectories(directory.resolve("src/main/typescript"));
        write(project.resolve(TypeScriptCompiler.LIBRARY_DIRECTORY + "/old/gone.d.ts"), "export {};");

        Path written = TypeScriptCompiler.writeEditorConfiguration(project, List.of(sources), Map.of("shop/items.d.ts", "export declare class Item {}"), Map.of());

        String configuration = Files.readString(written);
        assertEquals(project.resolve(TypeScriptCompiler.EDITOR_CONFIGURATION), written);
        assertTrue(configuration.contains("\"experimentalDecorators\": true"), configuration);
        assertTrue(configuration.contains("\"rootDirs\": [\"" + sources.toAbsolutePath().toString().replace(java.io.File.separatorChar, '/') + "\", \"./.micronaut/library\"]"), configuration);
        assertTrue(configuration.contains("\"./.micronaut/types\""), configuration);
        assertFalse(configuration.contains("\"paths\""), configuration);
        assertEquals("export declare class Item {}", Files.readString(project.resolve(TypeScriptCompiler.LIBRARY_DIRECTORY + "/shop/items.d.ts")));
        assertFalse(Files.exists(project.resolve(TypeScriptCompiler.LIBRARY_DIRECTORY + "/old/gone.d.ts")));

        // where the build was named the npm packages, a source outside the work directory finds them through it
        Files.createDirectories(project.resolve("node_modules"));
        configuration = Files.readString(TypeScriptCompiler.writeEditorConfiguration(project, List.of(sources), Map.of(), Map.of()));
        assertTrue(configuration.contains("\"paths\": { \"*\": [\"./node_modules/*\"] }"), configuration);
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
