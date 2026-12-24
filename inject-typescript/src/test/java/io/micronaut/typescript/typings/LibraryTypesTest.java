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

import io.micronaut.typescript.compiler.TypeScriptCompilationException;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The types of packages that are not selected, which the types of those selected name.
 */
class LibraryTypesTest {

    @Test
    void aTypeOfAnotherPackageThatTheApiNamesIsDeclaredAndWhatItNamesInTurnIsNot() throws Exception {
        JavaApiTypings.Result result = generate("io.micronaut.typescript.typings", NamesElsewhere.class);

        String api = result.files().get("java/io.micronaut.typescript.typings.d.ts");
        assertTrue(api.contains("import type { Drawing, Outline, Sign, Sketch } from \"java:io.micronaut.typescript.typings.elsewhere\";"), api);
        assertTrue(api.contains("part(): Outline.Part;"), api);
        String elsewhere = result.files().get("java/io.micronaut.typescript.typings.elsewhere.d.ts");
        assertTrue(elsewhere.contains("class Outline {"), elsewhere);
        assertTrue(elsewhere.contains("title(): string;"), elsewhere);
        assertTrue(elsewhere.contains("next(): any;"), elsewhere);
        assertFalse(elsewhere.contains("class NamedInTurn"), elsewhere);
    }

    @Test
    void aTypeOfAnotherPackageHasTheMembersOfItsSupertypesHoweverFarTheyAre() throws Exception {
        JavaApiTypings.Result result = generate("io.micronaut.typescript.typings", NamesElsewhere.class);

        String elsewhere = result.files().get("java/io.micronaut.typescript.typings.elsewhere.d.ts");
        assertTrue(elsewhere.contains("extends Shape<Drawing>"), elsewhere);
        String farther = result.files().get("java/io.micronaut.typescript.typings.farther.d.ts");
        assertTrue(farther.contains("interface Shape<S extends Shape<S> = any> extends Scalable<S> {}"), farther);
        assertTrue(farther.contains("scaled(factor: int): S;"), farther);
        // Java lets a method that overrides a generic one be without its type parameters
        assertTrue(farther.contains("corner<C extends Shape.Corner = any>(): C;"), farther);
        assertTrue(elsewhere.contains("corner(): Shape.Corner;\n        corner(): Shape.Corner;"), elsewhere);
        assertTrue(elsewhere.contains("unit(name: string): Drawing;\n        unit(name: string): Drawing;"), elsewhere);
        assertTrue(elsewhere.contains("copy(): Drawing;\n        copy(): Drawing;"), elsewhere);
        assertTrue(elsewhere.contains("page(): JavaList<T>;\n        page(): JavaList<T>;"), elsewhere);
        assertTrue(elsewhere.contains("lines(): JavaList<string>;\n        lines(): JavaList<string>;"), elsewhere);
        // but not where the other returns none of them
        assertTrue(elsewhere.contains("title(value: string): string;"), elsewhere);
        assertFalse(elsewhere.contains("title(value: string): string;\n        title(value: string)"), elsewhere);
        // what a supertype names is not declared for it
        assertTrue(farther.contains("unit(): any;"), farther);
        assertFalse(farther.contains("class Unit"), farther);
    }

    @Test
    @EnabledIfSystemProperty(named = "micronaut.typescript.tsc", matches = ".+")
    void aMethodThatOverridesAGenericOneReturnsWhatItDeclares(@TempDir Path directory) throws Exception {
        Path project = directory.toRealPath();
        generate("io.micronaut.typescript.typings", NamesElsewhere.class).writeTo(project.resolve(".micronaut/types"));
        String using = """
            import type { Drawing, Sketch } from "java:io.micronaut.typescript.typings.elsewhere";
            import type { Shape } from "java:io.micronaut.typescript.typings.farther";

            export function draw(drawing: Drawing, sketch: Sketch<number>): string {
                const shape: Shape<Drawing> = drawing;
                shape.scaled(2);
                return drawing.unit("cm").copy().title("a") + sketch.lines()[0].toUpperCase();
            }
            """;
        try (TypeScriptCompiler compiler = TypeScriptCompiler.start(Path.of(System.getProperty("micronaut.typescript.tsc")), project)) {
            compiler.compile(Map.of("app/draw.ts", using));

            Map<String, String> wrong = Map.of("app/draw.ts", using.replace("unit(\"cm\")", "unit<number>(\"cm\")"));
            String message = assertThrows(TypeScriptCompilationException.class, () -> compiler.compile(wrong)).getMessage();
            assertTrue(message.contains("type arguments"), message);
        }
    }

    @Test
    void aTypeHasThePublicMembersOfTheClassesItExtendsThatAreNotPublic() throws Exception {
        JavaApiTypings.Result result = generate("io.micronaut.typescript.typings", NamesElsewhere.class);

        String elsewhere = result.files().get("java/io.micronaut.typescript.typings.elsewhere.d.ts");
        assertTrue(elsewhere.contains("lettered(text: string): Sign;"), elsewhere);
        assertTrue(elsewhere.contains("painted(color: string): Sign;"), elsewhere);
        assertTrue(elsewhere.contains("export interface Sign extends Scalable<Sign> {}"), elsewhere);
        assertFalse(elsewhere.contains("primer()"), elsewhere);
        assertFalse(elsewhere.contains("Lettering"), elsewhere);
    }

    @Test
    void aClassThatIsNotPublicIsFoundAmongClassFilesThatAreGiven() throws Exception {
        List<byte[]> classFiles = new ArrayList<>();
        for (String name : List.of("Sign", "Lettering", "Lettering$Builder", "Lettering$Painted")) {
            try (InputStream stream = LibraryTypesTest.class.getResourceAsStream("elsewhere/" + name + ".class")) {
                classFiles.add(Objects.requireNonNull(stream, name).readAllBytes());
            }
        }

        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), classFiles, "io.micronaut.typescript.typings.elsewhere"::equals, Map.of());

        String elsewhere = result.files().get("java/io.micronaut.typescript.typings.elsewhere.d.ts");
        assertTrue(elsewhere.contains("lettered(text: string): Sign;"), elsewhere);
        assertTrue(elsewhere.contains("painted(color: string): Sign;"), elsewhere);
    }

    @Test
    void aTypeOfAnotherJarIsDeclaredToo() throws Exception {
        JavaApiTypings.Result result = generate("org.junit.jupiter.api", Assertions.class, AssertionFailedError.class);

        String api = result.files().get("java/org.junit.jupiter.api.d.ts");
        assertTrue(api.contains("build(): AssertionFailedError;"), api);
        assertTrue(result.files().get("java/org.opentest4j.d.ts").contains("class AssertionFailedError"), result.files().keySet().toString());
        // of a package that is declared in part, what nothing names is not there to import
        assertFalse(result.files().get("java/org.opentest4j.d.ts").contains("class TestAbortedException"), result.files().keySet().toString());
        assertFalse(result.files().containsKey("java/org.junit.jupiter.api.io.d.ts"), result.files().keySet().toString());
    }

    @Test
    void anImplementationPackageIsDeclaredOnlyWhereASourceImportsFromIt() throws Exception {
        List<Path> classpath = List.of(Path.of(NamesImplementation.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        Predicate<String> selected = name -> name.startsWith("io.micronaut.typescript.typings");

        JavaApiTypings.Result without = JavaApiTypings.generate(classpath, List.of(), selected, Set.of(), Map.of());
        assertTrue(without.files().get("java/io.micronaut.typescript.typings.d.ts").contains("entries(): any;"), without.files().toString());
        assertFalse(without.files().containsKey("java/io.micronaut.typescript.typings.impl.d.ts"), without.files().keySet().toString());

        Set<String> imported = JavaApiTypings.importedPackages(List.of("import { Entries } from \"java:io.micronaut.typescript.typings.impl\";"));
        JavaApiTypings.Result with = JavaApiTypings.generate(classpath, List.of(), "io.micronaut.typescript.typings"::equals, imported, Map.of());
        assertTrue(with.files().get("java/io.micronaut.typescript.typings.d.ts").contains("entries(): Entries;"), with.files().toString());
        String implementation = with.files().get("java/io.micronaut.typescript.typings.impl.d.ts");
        assertTrue(implementation.contains("class Entries {"), implementation);
        assertTrue(implementation.contains("first(name: string"), implementation);
    }

    @Test
    void aTypeThatExtendsOneThatIsNotOnTheClassPathIsLeftOut() throws Exception {
        byte[] extending;
        try (var stream = LibraryTypesTest.class.getResourceAsStream("ExtendsElsewhere.class")) {
            extending = stream.readAllBytes();
        }
        JavaApiTypings.Result alone = JavaApiTypings.generate(List.of(), List.of(extending), "io.micronaut.typescript.typings"::equals, Map.of());
        assertFalse(alone.files().containsKey("java/io.micronaut.typescript.typings.d.ts"), alone.files().toString());

        String api = generate("io.micronaut.typescript.typings", ExtendsElsewhere.class).files().get("java/io.micronaut.typescript.typings.d.ts");
        assertTrue(api.contains("export interface ExtendsElsewhere extends Outline {}"), api);
    }

    @Test
    void aJavaExceptionIsTheErrorOfJavaScriptWhereTheErrorOfJavaIsDeclaredBesideIt() throws IOException {
        Map<String, byte[]> types = JavaApiTypings.jdkTypes(List.of("import { AssertionError } from \"java:java.lang\";"), List.of());
        JavaApiTypings.Result result = JavaApiTypings.generate(List.of(), List.copyOf(types.values()), name -> name.startsWith("java."), Map.of());

        String lang = result.files().get("java/java.lang.d.ts");
        assertTrue(lang.contains("export class Error {"), lang);
        assertTrue(lang.contains("export interface Throwable extends globalThis.Error {}"), lang);
    }

    @Test
    void aPackageThatIsNoLongerDeclaredIsNotLeftBehind(@TempDir Path directory) throws Exception {
        generate("io.micronaut.typescript.typings", NamesElsewhere.class).writeTo(directory);
        Files.writeString(directory.resolve("other.d.ts"), "");
        Path elsewhere = directory.resolve("java/io.micronaut.typescript.typings.elsewhere.d.ts");
        assertTrue(Files.exists(elsewhere));

        JavaApiTypings.generate(List.of(), List.of(), name -> true, Map.of()).writeTo(directory);

        assertFalse(Files.exists(elsewhere));
        assertEquals(List.of("micronaut.d.ts", "other.d.ts"), names(directory));
    }

    private static List<String> names(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.filter(Files::isRegularFile).map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    // The declarations of one package, with the class path entries that hold the given classes
    private static JavaApiTypings.Result generate(String packageName, Class<?>... classes) throws IOException, URISyntaxException {
        List<Path> classpath = new ArrayList<>();
        for (Class<?> type : classes) {
            classpath.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()));
        }
        return JavaApiTypings.generate(classpath, packageName::equals, Map.of());
    }
}
