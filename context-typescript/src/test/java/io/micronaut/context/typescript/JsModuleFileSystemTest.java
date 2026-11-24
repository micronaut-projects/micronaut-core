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

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * The file system of the modules names a module by a path with slashes, on every platform, and reads the modules
 * of the class path by the path the build wrote them under.
 */
class JsModuleFileSystemTest {

    private final JsModuleFileSystem modules = new JsModuleFileSystem()
        .module("/app/shelf.js", "export const shelf = 1;")
        .module("/app/parts/index.js", "export const width = 80;")
        .module("/node_modules/joiner/index.mjs", "export const join = 1;")
        .packageImport("joiner", "/node_modules/joiner/index.mjs");

    @Test
    void everyPathIsAPathOfTheModulesAndNoneOfTheMachine() {
        assertEquals("/", modules.getSeparator());
        for (Path path : new Path[] {
            modules.parsePath("/app/shelf.js"),
            modules.parsePath("./labels"),
            modules.parsePath("joiner"),
            modules.parsePath("micronaut"),
            modules.parsePath("node:events"),
            modules.parsePath("java:jakarta.inject"),
            modules.parsePath(URI.create("node:events")),
            modules.parsePath(URI.create("java:jakarta.inject")),
            modules.parsePath(URI.create("file:///app/shelf.js")),
            modules.toAbsolutePath(modules.parsePath("app/shelf.js")),
            modules.toRealPath(modules.parsePath("/app/shelf")),
            modules.toRealPath(modules.parsePath("/app/parts")),
            modules.toRealPath(modules.parsePath("joiner")),
            modules.toRealPath(modules.parsePath("events")),
            modules.toRealPath(modules.parsePath("node:events")),
            modules.toRealPath(modules.parsePath("/app/nothing"))
        }) {
            assertInstanceOf(JsModulePath.class, path, path.toString());
        }
        // and each is the text it is on every platform
        assertEquals("node:events", modules.parsePath("node:events").toString());
        assertEquals("node:events", modules.toRealPath(modules.parsePath("events")).toString());
        assertEquals("/micronaut-java/jakarta.inject.mjs", modules.parsePath(URI.create("java:jakarta.inject")).toString());
        assertEquals("/micronaut-java/micronaut-helpers.mjs", modules.parsePath("micronaut").toString());
        assertEquals("/app/shelf.js", modules.toRealPath(modules.parsePath("/app/shelf")).toString());
        assertEquals("/app/parts/index.js", modules.toRealPath(modules.parsePath("/app/parts")).toString());
        assertEquals("/node_modules/joiner/index.mjs", modules.toRealPath(modules.parsePath("joiner")).toString());
        assertEquals("/app/shelf.js", modules.toAbsolutePath(modules.parsePath("app/shelf.js")).toString());
    }

    @Test
    void aModuleIsKeptByItsPathWithSlashesWhateverMadeThePath() throws IOException {
        assertEquals("/app/shelf.js", JsModuleFileSystem.key(JsModulePath.of("/app/shelf.js")));
        assertEquals("/app/shelf.js", JsModuleFileSystem.key(JsModulePath.of("app/./parts/../shelf.js")));
        // a path of the machine, as Path.of("/app/shelf.js") is on Windows, where it has backslashes and is not absolute
        assertEquals("/app/shelf.js", JsModuleFileSystem.key(JsModulePath.of("\\app\\shelf.js", "\\")));
        assertEquals("/app/shelf.js", JsModuleFileSystem.key(Path.of("/app/shelf.js")));
        // and such a path names the module it names with slashes
        assertEquals("export const shelf = 1;", read(modules, Path.of("/app/shelf.js")));
        assertEquals("/app/shelf.js", modules.toRealPath(Path.of("/app/shelf")).toString());
        assertEquals("/node_modules/joiner/index.mjs", modules.toRealPath(Path.of("joiner")).toString());
    }

    static String read(JsModuleFileSystem modules, Path path) throws IOException {
        try (SeekableByteChannel channel = modules.newByteChannel(path, Set.of())) {
            ByteBuffer content = ByteBuffer.allocate(Math.toIntExact(channel.size()));
            while (content.hasRemaining() && channel.read(content) >= 0) {
                // until all of it is read
            }
            return new String(content.array(), StandardCharsets.UTF_8);
        }
    }
}
