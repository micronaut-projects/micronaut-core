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
import io.micronaut.typescript.typings.NodeTypings;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What is kept beside the classes of the TypeScript sources they were written for, which a later compilation reads
 * from its class path: the declarations of each source, and the model of all of them.
 */
class TypeScriptCompileTest {

    @Test
    void aJunctionIsMadeForAPathCmdReadsAsItIsWrittenAndRefusedForAnother() throws IOException {
        assertEquals(List.of("cmd", "/c", "mklink", "/J", "C:\\Program Files (x86)\\work\\node_modules", "C:\\app\\node_modules"),
            TypeScriptCompile.junctionCommand(Path.of("C:\\Program Files (x86)\\work\\node_modules"), Path.of("C:\\app\\node_modules")));
        for (String path : List.of("C:\\a&b\\node_modules", "C:\\100%\\node_modules", "C:\\a|b", "C:\\a\"b", "C:\\a^b", "C:\\a\nb")) {
            IOException refused = assertThrows(IOException.class, () -> TypeScriptCompile.junctionCommand(Path.of("C:\\work\\node_modules"), Path.of(path)));
            assertTrue(refused.getMessage().contains("cmd.exe"), refused.getMessage());
        }
    }

    @TempDir
    Path directory;

    @Test
    void anInstallationOfNpmPackagesIsToldFromAnother() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        assertEquals("", TypeScriptCompile.installed(null));
        assertEquals("", TypeScriptCompile.installed(nodeModules));
        write(nodeModules.resolve("left-pad/package.json"), "{ \"name\": \"left-pad\", \"version\": \"1.0.0\" }\n");
        write(nodeModules.resolve("@scope/tool/package.json"), "{ \"name\": \"@scope/tool\", \"version\": \"2.0.0\" }\n");
        write(nodeModules.resolve(".bin/tool"), "#!/bin/sh\n");
        String first = TypeScriptCompile.installed(nodeModules);
        assertEquals(first, TypeScriptCompile.installed(nodeModules));
        assertTrue(first.contains("left-pad ") && first.contains("@scope/tool "), first);

        // another version of a package, whatever installed it
        write(nodeModules.resolve("left-pad/package.json"), "{ \"name\": \"left-pad\", \"version\": \"1.0.10\" }\n");
        String upgraded = TypeScriptCompile.installed(nodeModules);
        assertNotEquals(first, upgraded);
        write(nodeModules.resolve("@scope/tool/package.json"), "{ \"name\": \"@scope/tool\", \"version\": \"2.10.0\" }\n");
        String scoped = TypeScriptCompile.installed(nodeModules);
        assertNotEquals(upgraded, scoped);

        // another package
        write(nodeModules.resolve("right-pad/package.json"), "{ \"name\": \"right-pad\", \"version\": \"1.0.0\" }\n");
        String added = TypeScriptCompile.installed(nodeModules);
        assertNotEquals(scoped, added);

        // and what npm, pnpm and Yarn keep of an installation
        String last = added;
        for (String kept : List.of(".package-lock.json", ".modules.yaml", ".yarn-state.yml")) {
            write(nodeModules.resolve(kept), "installed\n");
            String now = TypeScriptCompile.installed(nodeModules);
            assertNotEquals(last, now, kept);
            last = now;
        }
    }

    @Test
    void whatTheProcessorsAreLoadedFromIsToldFromAnotherReleaseOfIt() throws IOException {
        // a directory of classes with a processor, as a build of several projects has it
        Path classes = directory.resolve("classes");
        write(classes.resolve("META-INF/services/javax.annotation.processing.Processor"), "app.Processor\n");
        write(classes.resolve("app/Processor.class"), "one");
        // a jar with a visitor, and one with nothing of the kind
        Path jar = directory.resolve("visitors.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new ZipEntry("META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor"));
            out.write("app.Visitor\n".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Path other = directory.resolve("other.jar");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(other))) {
            out.putNextEntry(new ZipEntry("app/Other.class"));
            out.closeEntry();
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL(), jar.toUri().toURL(), other.toUri().toURL()}, null)) {
            Set<Path> containers = TypeScriptCompile.containers(loader);
            assertTrue(containers.contains(classes.toAbsolutePath().normalize()), containers.toString());
            assertTrue(containers.contains(jar.toAbsolutePath().normalize()), containers.toString());
            assertFalse(containers.contains(other.toAbsolutePath().normalize()), containers.toString());
        }

        String first = TypeScriptCompile.stamp(classes);
        assertEquals(first, TypeScriptCompile.stamp(classes));
        write(classes.resolve("app/Processor.class"), "another");
        assertNotEquals(first, TypeScriptCompile.stamp(classes));
        String packed = TypeScriptCompile.stamp(jar);
        Files.write(jar, new byte[] {1, 2, 3});
        assertNotEquals(packed, TypeScriptCompile.stamp(jar));
        // and the JDK that runs the tool is part of what tells the tool from another
        assertTrue(TypeScriptCompile.tools().startsWith("jdk " + Runtime.version() + " "));
    }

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

    @Test
    void theModulesOfNodeTheRunTimeHasAreDeclaredToTheCompiler() throws IOException {
        Assumptions.assumeTrue(System.getProperty("micronaut.typescript.tsc") != null, "the TypeScript compiler is not named");
        Path sources = directory.resolve("src");
        write(sources.resolve("shop/files.ts"), """
            import { EventEmitter, once } from "node:events";
            import BareEmitter from "events";
            import * as path from "node:path";
            import { Buffer } from "node:buffer";
            import { format, inspect, promisify } from "util";
            import assert from "node:assert";
            import { strictEqual } from "node:assert/strict";

            export async function label(file: string): Promise<string> {
                const emitter: EventEmitter = new BareEmitter();
                const seen: Promise<unknown[]> = once(emitter, "seen");
                emitter.emit("seen", path.extname(file));
                const bytes: Uint8Array = Buffer.from(file, "utf8");
                assert(bytes.length > 0);
                strictEqual(typeof promisify, "function");
                const home: string | undefined = process.env.HOME;
                return format("%s %s %s", inspect(await seen), Buffer.from(bytes).toString("hex"), home ?? process.platform);
            }
            """);

        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        boolean compiled = compile(sources, null, messages);

        assertTrue(compiled, messages.toString(StandardCharsets.UTF_8));
        assertTrue(Files.exists(directory.resolve("work/.micronaut/types").resolve(NodeTypings.FILE)));
        String module = Files.readString(directory.resolve("classes/META-INF/micronaut/typescript/modules/shop/files.js"));
        assertTrue(module.contains("from \"node:events\"") && module.contains("from \"util\""), module);
    }

    @Test
    void whatTheRunTimeHasNotOfNodeIsNotDeclared() throws IOException {
        Assumptions.assumeTrue(System.getProperty("micronaut.typescript.tsc") != null, "the TypeScript compiler is not named");
        Path sources = directory.resolve("src");
        write(sources.resolve("shop/files.ts"), """
            import { readFileSync } from "node:fs";
            import { EventEmitter } from "node:events";

            export function read(file: string): string {
                new EventEmitter().setEncoding("utf8");
                return readFileSync(file, process.argv[0]);
            }
            """);

        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        boolean compiled = compile(sources, null, messages);

        String reported = messages.toString(StandardCharsets.UTF_8);
        assertFalse(compiled, reported);
        assertTrue(reported.contains("Cannot find name 'node:fs'"), reported);
        assertTrue(reported.contains("Property 'setEncoding' does not exist"), reported);
        assertTrue(reported.contains("Property 'argv' does not exist"), reported);
    }

    @Test
    void aProjectWithDeclarationsOfNodeOfItsOwnIsNotGivenThoseOfTheRunTime() throws IOException {
        Assumptions.assumeTrue(System.getProperty("micronaut.typescript.tsc") != null, "the TypeScript compiler is not named");
        Path sources = directory.resolve("src");
        Path nodeModules = directory.resolve("node_modules");
        // a stand-in for the package, with one module of Node.js that the run time has not
        write(nodeModules.resolve("@types/node/package.json"), "{ \"name\": \"@types/node\", \"version\": \"24.0.0\", \"types\": \"index.d.ts\" }");
        write(nodeModules.resolve("@types/node/index.d.ts"), "declare module \"node:fs\" { export function readFileSync(path: string): string; }");
        write(sources.resolve("shop/files.ts"), """
            /// <reference types="node" />
            import { readFileSync } from "node:fs";

            export function read(file: string): string {
                return readFileSync(file);
            }
            """);
        // declarations a compilation before wrote, when the package was not installed
        write(directory.resolve("work/.micronaut/types").resolve(NodeTypings.FILE), "declare module \"node:events\" { }");

        // the module compiles by those declarations, and is told of with its line since it could not be loaded
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        assertFalse(compile(sources, nodeModules, messages));
        String refused = messages.toString(StandardCharsets.UTF_8);
        assertTrue(refused.contains(sources.resolve("shop/files.ts") + "(2,30): Cannot find module 'node:fs' at run time: it is a module of Node.js"), refused);
        assertTrue(refused.contains("java.nio.file.Files"), refused);
        assertFalse(Files.exists(directory.resolve("work/.micronaut/types").resolve(NodeTypings.FILE)));

        // one that imports it where it may catch the failure is compiled
        write(sources.resolve("shop/files.ts"), """
            /// <reference types="node" />
            export async function read(file: string): Promise<string> {
                const { readFileSync } = await import("node:fs");
                return readFileSync(file);
            }
            """);
        messages.reset();
        assertTrue(compile(sources, nodeModules, messages), messages.toString(StandardCharsets.UTF_8));
        String warned = messages.toString(StandardCharsets.UTF_8);
        assertTrue(warned.contains("warning: " + sources.resolve("shop/files.ts") + "(3,43): Cannot find module 'node:fs' at run time"), warned);
        assertTrue(warned.contains("The import fails if the module makes it"), warned);

        // without the reference the package is not part of the compilation: a project names it where it wants it
        write(sources.resolve("shop/files.ts"), "import { readFileSync } from \"node:fs\";\nexport const read = readFileSync;\n");
        messages.reset();
        assertFalse(compile(sources, nodeModules, messages));
        assertTrue(messages.toString(StandardCharsets.UTF_8).contains("Cannot find name 'node:fs'"), messages.toString(StandardCharsets.UTF_8));
    }

    @Test
    void whatAPackageHasDeclarationsForAndNoModuleIsNotImported() throws IOException {
        Assumptions.assumeTrue(System.getProperty("micronaut.typescript.tsc") != null, "the TypeScript compiler is not named");
        Path sources = directory.resolve("src");
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules.resolve("kit/package.json"), """
            { "name": "kit", "type": "module", "exports": { ".": { "types": "./index.d.ts", "default": "./index.js" }, "./saw": { "types": "./saw.d.ts", "default": "./saw.js" } } }
            """);
        write(nodeModules.resolve("kit/index.js"), "export const kit = 1;\n");
        write(nodeModules.resolve("kit/index.d.ts"), "export declare const kit: number;\nexport interface Kit { size: number; }\n");
        write(nodeModules.resolve("kit/saw.d.ts"), "export declare const saw: number;\nexport interface Saw { size: number; }\n");
        write(nodeModules.resolve("dash/package.json"), "{ \"name\": \"dash\", \"main\": \"dash.js\" }");
        write(nodeModules.resolve("dash/dash.js"), "exports.dash = 1;\n");
        write(nodeModules.resolve("dash/get.js"), "module.exports = function get() { };\n");
        write(nodeModules.resolve("dash/get.d.ts"), "declare function get(): void;\nexport default get;\n");
        write(nodeModules.resolve("@types/legacy/package.json"), "{ \"name\": \"@types/legacy\", \"version\": \"1.0.0\", \"types\": \"index.d.ts\" }");
        write(nodeModules.resolve("@types/legacy/index.d.ts"), "export declare const legacy: number;\n");
        write(sources.resolve("shop/tools.ts"), """
            import { kit, type Kit } from "kit";
            import type { Saw } from "kit/saw";
            import get from "dash/get";

            export function tools(saw: Saw, other: Kit): number {
                get();
                return kit + saw.size + other.size;
            }
            """);

        // a type is nothing the module imports, and a file of a package that says nothing of what it exports is there
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        assertTrue(compile(sources, nodeModules, messages), messages.toString(StandardCharsets.UTF_8));
        assertFalse(messages.toString(StandardCharsets.UTF_8).contains("Cannot find module"), messages.toString(StandardCharsets.UTF_8));

        write(sources.resolve("shop/saws.ts"), """
            // import { saw } from "kit/saw";
            import { saw } from "kit/saw";
            import { legacy } from "legacy";

            export const saws = saw + legacy;
            """);
        messages.reset();
        assertFalse(compile(sources, nodeModules, messages));
        String refused = messages.toString(StandardCharsets.UTF_8);
        assertTrue(refused.contains(sources.resolve("shop/saws.ts") + "(2,21): Cannot find module 'kit/saw' at run time: the package kit has no such module"), refused);
        assertTrue(refused.contains(sources.resolve("shop/saws.ts") + "(3,24): Cannot find module 'legacy' at run time: the package legacy is not installed in"), refused);

        // a module that the application itself declares may be one it brings another way
        write(sources.resolve("shop/brought.d.ts"), "declare module \"brought\" { export const brought: number; }\n");
        write(sources.resolve("shop/saws.ts"), "import { brought } from \"brought\";\n\nexport const saws = brought;\n");
        messages.reset();
        assertTrue(compile(sources, nodeModules, messages), messages.toString(StandardCharsets.UTF_8));
        String warned = messages.toString(StandardCharsets.UTF_8);
        assertTrue(warned.contains("warning: " + sources.resolve("shop/saws.ts") + "(1,25): Cannot find module 'brought' at run time: the package brought is not installed in"), warned);
    }

    @Test
    void aTestFileAmongSourcesWhoseTestsAreElsewhereIsLeftOutAndNamed() throws IOException {
        Path sources = directory.resolve("src");
        Path tests = directory.resolve("test");
        Path file = sources.resolve("shop/items.test.ts");
        write(file, "import { expect, test } from \"vitest\";\ntest(\"adds\", () => expect(1 + 1).toBe(2));\n");
        // nothing is left to compile, so no compiler is started: none is there
        List<String> messages = new ArrayList<>();
        assertTrue(leavingOutTests(sources, tests, null).run(messages::add));
        assertEquals(List.of("warning: 1 test file(s) among the sources are not compiled, since the tests of these sources are in " + tests + ": [" + file + "]"), messages);
        assertFalse(Files.exists(directory.resolve("classes")));

        // a build is told each time it runs
        messages.clear();
        assertTrue(leavingOutTests(sources, tests, null).run(messages::add));
        assertEquals(1, messages.size());

        // what compiles on every edit is told once, and again when the files are others
        try (TypeScriptCompile.Session session = new TypeScriptCompile.Session()) {
            messages.clear();
            assertTrue(leavingOutTests(sources, tests, session).run(messages::add));
            assertTrue(leavingOutTests(sources, tests, session).run(messages::add));
            assertEquals(1, messages.size(), messages.toString());
            Path other = sources.resolve("shop/orders.spec.ts");
            write(other, "export {};\n");
            assertTrue(leavingOutTests(sources, tests, session).run(messages::add));
            assertEquals(2, messages.size(), messages.toString());
            assertTrue(messages.get(1).startsWith("warning: 2 test file(s)") && messages.get(1).endsWith("[" + file + ", " + other + "]"), messages.toString());
            Files.delete(file);
            Files.delete(other);
            assertTrue(leavingOutTests(sources, tests, session).run(messages::add));
            assertEquals(2, messages.size(), messages.toString());
            write(file, "export {};\n");
            assertTrue(leavingOutTests(sources, tests, session).run(messages::add));
            assertEquals(3, messages.size(), messages.toString());
        }
    }

    private TypeScriptCompile leavingOutTests(Path sources, Path tests, TypeScriptCompile.Session session) {
        TypeScriptCompile compile = new TypeScriptCompile(directory.resolve("no-compiler"), List.of(sources), List.of(), directory.resolve("classes"), directory.resolve("work"),
            List.of(), List.of()).testsIn(tests).incremental(session != null);
        return session == null ? compile : compile.session(session);
    }

    private boolean compile(Path sources, Path nodeModules, ByteArrayOutputStream messages) {
        List<Path> classpath = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            classpath.add(Path.of(entry));
        }
        TypeScriptCompile compile = new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), List.of(sources), classpath,
            directory.resolve("classes"), directory.resolve("work"), List.of(), List.of());
        if (nodeModules != null) {
            compile.nodeModules(nodeModules);
        }
        return compile.run(new PrintStream(messages, true, StandardCharsets.UTF_8));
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
