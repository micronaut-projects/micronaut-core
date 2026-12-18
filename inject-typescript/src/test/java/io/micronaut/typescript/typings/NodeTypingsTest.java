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
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The declarations of what the run time has of Node.js.
 */
class NodeTypingsTest {

    @TempDir
    Path directory;

    @Test
    void everyModuleIsDeclaredByBothItsNames() throws IOException {
        assertTrue(NodeTypings.writeTo(directory, null));

        Set<String> declared = new TreeSet<>();
        Matcher module = Pattern.compile("^declare module \"([^\"]+)\"", Pattern.MULTILINE).matcher(Files.readString(directory.resolve(NodeTypings.FILE)));
        while (module.find()) {
            declared.add(module.group(1));
        }
        Set<String> expected = new TreeSet<>();
        for (String name : NodeTypings.MODULES) {
            expected.add(name);
            expected.add("node:" + name);
        }
        assertEquals(expected, declared);
    }

    @Test
    void aSpecifierIsAModuleOfTheRunTimeWithTheSchemeOrWithoutIt() {
        assertEquals("node:events", NodeTypings.module("events"));
        assertEquals("node:events", NodeTypings.module("node:events"));
        assertEquals("node:assert/strict", NodeTypings.module("assert/strict"));
        assertNull(NodeTypings.module("fs"));
        assertNull(NodeTypings.module("node:fs"));
        assertNull(NodeTypings.module("./events"));
    }

    @Test
    void aProjectThatHasTheDeclarationsOfNodeIsNotGivenThese() throws IOException {
        Path nodeModules = Files.createDirectories(directory.resolve("node_modules"));
        assertTrue(NodeTypings.writeTo(directory.resolve("types"), nodeModules));
        assertTrue(Files.exists(directory.resolve("types").resolve(NodeTypings.FILE)));

        Files.createDirectories(nodeModules.resolve("@types/node"));
        assertFalse(NodeTypings.writeTo(directory.resolve("types"), nodeModules));
        assertFalse(Files.exists(directory.resolve("types").resolve(NodeTypings.FILE)));
    }

    @Test
    void aProjectThatHasTheDeclarationsOfNodeOnlyForAPackageItDependsOnIsGivenThese() throws IOException {
        Path nodeModules = Files.createDirectories(directory.resolve("node_modules/@types/node"));
        Files.writeString(directory.resolve("package.json"), "{\"dependencies\": {\"pkg\": \"1.0.0\"}}");

        assertTrue(NodeTypings.writeTo(directory.resolve("types"), nodeModules.getParent().getParent()));
        assertTrue(Files.exists(directory.resolve("types").resolve(NodeTypings.FILE)));

        // named for another reason than a dependency of the project
        Files.writeString(directory.resolve("package.json"), "{\"dependencies\": {\"pkg\": \"1.0.0\"}, \"overrides\": {\"@types/node\": \"^22.0.0\"}}");
        assertTrue(NodeTypings.writeTo(directory.resolve("types"), nodeModules.getParent().getParent()));

        Files.writeString(directory.resolve("package.json"), "{\"devDependencies\": {\"@types/node\": \"^22.0.0\"}}");
        assertFalse(NodeTypings.writeTo(directory.resolve("types"), nodeModules.getParent().getParent()));
        assertFalse(Files.exists(directory.resolve("types").resolve(NodeTypings.FILE)));
    }
}
