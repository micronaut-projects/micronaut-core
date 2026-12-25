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
package io.micronaut.context.typescript;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The paths of the modules are read by rules of their own, which are the same on every platform: nothing here asks
 * the file system of the machine, so what holds on one platform holds on the others.
 */
class JsModulePathTest {

    @Test
    void aPathIsItsTextWithSlashes() {
        assertEquals("/app/books.js", JsModulePath.of("/app/books.js").toString());
        assertEquals("/app/books.js", JsModulePath.of("//app///books.js/").toString());
        assertEquals("/", JsModulePath.of("//").toString());
        assertEquals("", JsModulePath.of("").toString());
        // what the file system of Windows refuses, or reads as a drive
        assertEquals("node:events", JsModulePath.of("node:events").toString());
        assertEquals("/app/a<b>|c?.js", JsModulePath.of("/app/a<b>|c?.js").toString());
        // a backslash is a character of a name, as it is in a specifier of JavaScript
        assertEquals(1, JsModulePath.of("a\\b").getNameCount());
    }

    @Test
    void aPathThatStartsWithASlashIsAbsolute() {
        assertTrue(JsModulePath.of("/app/books.js").isAbsolute());
        assertEquals(JsModulePath.ROOT, JsModulePath.of("/app/books.js").getRoot());
        assertFalse(JsModulePath.of("app/books.js").isAbsolute());
        assertFalse(JsModulePath.of("node:events").isAbsolute());
        assertNull(JsModulePath.of("chai").getRoot());
        assertEquals("/chai", JsModulePath.of("chai").toAbsolutePath().toString());
    }

    @Test
    void namesAndParentsAreReadFromTheText() {
        Path path = JsModulePath.of("/node_modules/@marks/brackets/square.js");

        assertEquals("square.js", path.getFileName().toString());
        assertEquals("/node_modules/@marks/brackets", path.getParent().toString());
        assertEquals(4, path.getNameCount());
        assertEquals("@marks", path.getName(1).toString());
        assertEquals("@marks/brackets", path.subpath(1, 3).toString());
        List<String> names = new ArrayList<>();
        path.forEach(name -> names.add(name.toString()));
        assertEquals(List.of("node_modules", "@marks", "brackets", "square.js"), names);
        assertEquals("/", JsModulePath.of("/app").getParent().toString());
        assertNull(JsModulePath.of("app").getParent());
        assertNull(JsModulePath.ROOT.getParent());
        assertNull(JsModulePath.ROOT.getFileName());
        assertEquals(0, JsModulePath.ROOT.getNameCount());
        // the empty path has one name, which is empty, as the JDK has it
        assertEquals(1, JsModulePath.of("").getNameCount());
        assertEquals("", JsModulePath.of("").getName(0).toString());
    }

    @Test
    void anImportIsResolvedAgainstTheModuleThatImports() {
        Path module = JsModulePath.of("/app/shelf.js");

        assertEquals("/app/./labels", module.resolveSibling("./labels").toString());
        assertEquals("/app/labels", module.resolveSibling("./labels").normalize().toString());
        assertEquals("/shared/sizes.js", module.resolveSibling("../shared/sizes.js").normalize().toString());
        assertEquals("/shared/sizes.js", module.resolveSibling("/shared/sizes.js").toString());
        assertEquals("/app/shelf.js/index.js", module.resolve("index.js").toString());
        assertEquals("/app", JsModulePath.ROOT.resolve("app").toString());
        assertEquals("/app/shelf.js", module.resolve("").toString());
        assertEquals("labels", JsModulePath.of("shelf.js").resolveSibling("labels").toString());
        // the root has no parent, and a relative path keeps the steps that lead out of it
        assertEquals("/", JsModulePath.of("/..").normalize().toString());
        assertEquals("/app", JsModulePath.of("/../app/.").normalize().toString());
        assertEquals("../a", JsModulePath.of("../a").normalize().toString());
        assertEquals("..", JsModulePath.of("a/../..").normalize().toString());
        assertEquals("", JsModulePath.of(".").normalize().toString());
        assertEquals("node:path/posix", JsModulePath.of("node:path/posix").normalize().toString());
    }

    @Test
    void aPathStartsAndEndsWithWholeNames() {
        Path module = JsModulePath.of("/micronaut-java/jakarta.inject.mjs");

        assertTrue(module.startsWith(JsModulePath.of("/micronaut-java")));
        assertTrue(module.startsWith("/micronaut-java"));
        assertTrue(module.startsWith(JsModulePath.ROOT));
        assertFalse(module.startsWith("/micronaut"));
        assertFalse(module.startsWith("micronaut-java"));
        assertTrue(module.endsWith("jakarta.inject.mjs"));
        assertFalse(module.endsWith("inject.mjs"));
        assertTrue(module.endsWith(module));
        // a path of the machine is no prefix of a path of a module
        assertFalse(module.startsWith(Path.of("/micronaut-java")));
        assertEquals("../shared/sizes.js", JsModulePath.of("/app").relativize(JsModulePath.of("/shared/sizes.js")).toString());
        assertEquals("", module.relativize(module).toString());
    }

    @Test
    void aPathIsEqualToAPathOfTheSameText() {
        assertEquals(JsModulePath.of("/app/books.js"), JsModulePath.of("/app//books.js"));
        assertEquals(JsModulePath.of("/app/books.js").hashCode(), JsModulePath.of("/app/books.js").hashCode());
        assertFalse(JsModulePath.of("/app/books.js").equals(Path.of("/app/books.js")));
        assertTrue(JsModulePath.of("/a").compareTo(JsModulePath.of("/b")) < 0);
        assertTrue(Set.of(JsModulePath.of("/a")).contains(JsModulePath.of("/a")));
    }

    @Test
    void theAddressOfAPathIsAFile() {
        assertEquals(URI.create("file:///app/books.js"), JsModulePath.of("/app/books.js").toUri());
        assertEquals("/app/my books.js", JsModulePath.of("/app/my books.js").toUri().getPath());
        assertEquals("file", JsModulePath.of("node:events").toUri().getScheme());
    }

    @Test
    void aPathBelongsToNoFileSystemOfTheMachine() {
        Path path = JsModulePath.of("/app/books.js");

        assertThrows(UnsupportedOperationException.class, path::getFileSystem);
        assertThrows(UnsupportedOperationException.class, path::toFile);
        assertThrows(UnsupportedOperationException.class, path::toRealPath);
    }

    @Test
    void aPathOfAnotherFileSystemIsReadWithTheSeparatorOfThatSystem() {
        // Path.of("/app/books.js") has backslashes on Windows, and not absolute there
        assertEquals("/app/books.js", JsModulePath.of("\\app\\books.js", "\\").toString());
        assertTrue(JsModulePath.of("\\app\\books.js", "\\").isAbsolute());
        assertEquals("/app/../shared/sizes.js", JsModulePath.of("\\app\\..\\shared\\sizes.js", "\\").toString());
        assertEquals("node_modules/chai/index.js", JsModulePath.of("node_modules\\chai\\index.js", "\\").toString());
        assertEquals("/app/books.js", JsModulePath.of("/app/books.js", "/").toString());
        // and a path of this machine is read with its own
        assertEquals("/app/books.js", JsModulePath.of(Path.of("/app/books.js")).toString());
        assertInstanceOf(JsModulePath.class, JsModulePath.of(Path.of("app", "books.js")));
        assertEquals("app/books.js", JsModulePath.of(Path.of("app", "books.js")).toString());
    }
}
