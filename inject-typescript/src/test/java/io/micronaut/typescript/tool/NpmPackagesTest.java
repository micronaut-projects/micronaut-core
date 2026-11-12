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

        assertEquals(Map.of(
            "@scope/runner", "/node_modules/@scope/runner/dist/index.js",
            "@scope/runner/utils", "/node_modules/@scope/runner/dist/utils.js",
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
            "paths /node_modules/paths/dist/index.mjs"), Files.readAllLines(output.resolve(NpmPackages.IMPORTS)));
    }

    private static void write(Path nodeModules, String path, String content) throws IOException {
        Path file = nodeModules.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
