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
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationImportsTest {

    @TempDir
    Path directory;

    @Test
    void aNameThatIsNoPathOfTheFileSystemIsLookedUpAsAnyOther() throws IOException {
        // Windows has no path with a colon, as in node:fs, and no file system has one with this character
        String name = "odd\0name";
        assertThrows(InvalidPathException.class, () -> directory.resolve(name));
        String source = "export const odd = () => import(\"" + name + "\");\n";
        Path sources = Files.createDirectories(directory.resolve("sources"));
        Files.writeString(sources.resolve("app.ts"), source);
        Path installed = Files.createDirectories(directory.resolve("node_modules"));
        Path library = Files.createDirectories(directory.resolve("library"));

        List<String> messages = new ArrayList<>();
        assertTrue(new ApplicationImports(List.of(sources), installed, Set.of(), List.of(library)).check(Map.of("/app.js", source), messages::add));
        assertEquals(1, messages.size(), messages::toString);
        assertTrue(messages.get(0).startsWith("warning: ") && messages.get(0).contains("Cannot find module '" + name + "' at run time"), messages::toString);

        // a library may have a module by the name all the same
        Path imports = library.resolve(NpmPackages.IMPORTS_FILE);
        Files.createDirectories(imports.getParent());
        Files.writeString(imports, name + " /node_modules/odd/index.js\n");
        messages.clear();
        assertTrue(new ApplicationImports(List.of(sources), installed, Set.of(), List.of(library)).check(Map.of("/app.js", source), messages::add));
        assertEquals(List.of(), messages);
    }
}
