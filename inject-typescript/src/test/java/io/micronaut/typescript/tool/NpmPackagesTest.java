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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which module each name of a package stands for, read from a {@code node_modules} directory.
 */
class NpmPackagesTest {

    @TempDir
    Path directory;

    @Test
    void theNamesOfAPackageAreItsExportsAndThoseOfWhatItDependsOn() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "@scope/runner/package.json", """
            {"name": "@scope/runner", "type": "module",
             "exports": {".": {"types": "./dist/index.d.ts", "default": "./dist/index.js"},
                         "./utils": {"import": "./dist/utils.js", "require": "./dist/utils.cjs"},
                         "./*": "./*"},
             "dependencies": {"paths": "^1.0.0", "old": "^1.0.0", "@types/paths": "^1.0.0"}}""");
        write(nodeModules, "@scope/runner/dist/index.js", "export {};");
        write(nodeModules, "@scope/runner/dist/index.d.ts", "export {};");
        write(nodeModules, "@scope/runner/dist/utils.js", "export {};");
        write(nodeModules, "@scope/runner/dist/utils.cjs", "module.exports = {};");
        // conditions select the module format, among alternatives where an export lists them, and a file ending in
        // .mjs is a module whatever the package says
        write(nodeModules, "paths/package.json", """
            {"name": "paths", "main": "./dist/index.cjs",
             "exports": {".": [{"import": {"types": "./dist/index.d.mts", "default": "./dist/index.mjs"}, "require": "./dist/index.cjs"}, "./dist/index.cjs"]}}""");
        write(nodeModules, "paths/dist/index.mjs", "export {};");
        write(nodeModules, "paths/dist/index.cjs", "module.exports = {};");
        // a package in the CommonJS format has nothing the run time can import
        write(nodeModules, "old/package.json", "{\"name\": \"old\", \"main\": \"index.js\"}");
        write(nodeModules, "old/index.js", "module.exports = {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("@scope/runner", "absent"));

        // "./*" stands for every module of the package by its path
        assertEquals(Map.of(
            "@scope/runner", "/node_modules/@scope/runner/dist/index.js",
            "@scope/runner/utils", "/node_modules/@scope/runner/dist/utils.js",
            "@scope/runner/dist/index.js", "/node_modules/@scope/runner/dist/index.js",
            "@scope/runner/dist/utils.js", "/node_modules/@scope/runner/dist/utils.js",
            "paths", "/node_modules/paths/dist/index.mjs"), packages.imports());
        assertEquals(List.of(
            "/node_modules/@scope/runner/dist/index.js",
            "/node_modules/@scope/runner/dist/utils.js",
            "/node_modules/paths/dist/index.mjs"), packages.files().keySet().stream().sorted().toList());
        assertEquals(2, packages.leftOut().size());
        assertTrue(packages.leftOut().stream().anyMatch(reason -> reason.startsWith("old: ")), packages.leftOut().toString());
        assertTrue(packages.leftOut().stream().anyMatch(reason -> reason.startsWith("absent: ")), packages.leftOut().toString());

        Path output = directory.resolve("classes");
        packages.writeTo(output);
        assertTrue(Files.isRegularFile(output.resolve("META-INF/micronaut/typescript/modules/node_modules/paths/dist/index.mjs")));
        assertEquals(List.of(
            "@scope/runner /node_modules/@scope/runner/dist/index.js",
            "@scope/runner/utils /node_modules/@scope/runner/dist/utils.js",
            "@scope/runner/dist/index.js /node_modules/@scope/runner/dist/index.js",
            "@scope/runner/dist/utils.js /node_modules/@scope/runner/dist/utils.js",
            "paths /node_modules/paths/dist/index.mjs"), Files.readAllLines(output.resolve(NpmPackages.IMPORTS)));
    }

    @Test
    void aPatternOfTheExportsStandsForTheFilesItMatchesAndNullHidesThem() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "kit/package.json", """
            {"name": "kit", "type": "module",
             "exports": {".": "./dist/index.js",
                         "./tools/*": {"import": "./dist/tools/*.js", "require": "./cjs/tools/*.cjs"},
                         "./tools/internal/*": null,
                         "./tools/special": "./dist/special.js",
                         "./locale/*.json": "./locale/*.json"}}""");
        write(nodeModules, "kit/dist/index.js", "export {};");
        write(nodeModules, "kit/dist/special.js", "export {};");
        write(nodeModules, "kit/dist/tools/hammer.js", "export {};");
        write(nodeModules, "kit/dist/tools/saws/fret.js", "export {};");
        write(nodeModules, "kit/dist/tools/internal/secret.js", "export {};");
        write(nodeModules, "kit/cjs/tools/hammer.cjs", "module.exports = {};");
        write(nodeModules, "kit/locale/en.json", "{}");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("kit"));

        // a name in full comes before a pattern, a * matches across directories, and what is no module is not taken
        assertEquals(Map.of(
            "kit", "/node_modules/kit/dist/index.js",
            "kit/tools/special", "/node_modules/kit/dist/special.js",
            "kit/tools/hammer", "/node_modules/kit/dist/tools/hammer.js",
            "kit/tools/saws/fret", "/node_modules/kit/dist/tools/saws/fret.js"), packages.imports());
        assertEquals(List.of(), packages.leftOut());
    }

    @Test
    void aPackageInstalledBelowAnotherIsReported() throws IOException {
        Path nodeModules = directory.resolve("node_modules");
        write(nodeModules, "runner/package.json", """
            {"name": "runner", "type": "module", "exports": "./index.js", "dependencies": {"joiner": "^2.0.0", "@marks/pad": "^1.0.0"}}""");
        write(nodeModules, "runner/index.js", "export {};");
        // the versions runner needs, installed below it: one differs from that at the top, one is only there
        write(nodeModules, "runner/node_modules/joiner/package.json", """
            {"name": "joiner", "version": "2.0.0", "type": "module", "exports": "./two.js"}""");
        write(nodeModules, "runner/node_modules/joiner/two.js", "export {};");
        write(nodeModules, "runner/node_modules/@marks/pad/package.json", """
            {"name": "@marks/pad", "version": "1.2.0", "type": "module", "exports": "./pad.js"}""");
        write(nodeModules, "runner/node_modules/@marks/pad/pad.js", "export {};");
        write(nodeModules, "joiner/package.json", "{\"name\": \"joiner\", \"version\": \"1.0.0\", \"type\": \"module\", \"exports\": \"./one.js\"}");
        write(nodeModules, "joiner/one.js", "export {};");

        NpmPackages packages = NpmPackages.read(nodeModules, List.of("runner"));

        // the run time is told the name a package is imported by, and not which module imports it
        assertEquals(Map.of("runner", "/node_modules/runner/index.js", "joiner", "/node_modules/joiner/one.js"), packages.imports());
        assertEquals(List.of(
            "@marks/pad 1.2.0, installed below runner: a package is imported by its name alone, so runner is given none, since none is installed at the top",
            "joiner 2.0.0, installed below runner: a package is imported by its name alone, so runner is given the one installed at the top, 1.0.0",
            "@marks/pad: not installed in " + nodeModules), packages.leftOut());
    }

    private static void write(Path nodeModules, String path, String content) throws IOException {
        Path file = nodeModules.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
