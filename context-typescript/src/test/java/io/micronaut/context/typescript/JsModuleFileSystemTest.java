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

import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    // A scheme of the run time names one file of the modules it writes, and only where the specifier begins with it
    // or the module loader resolved it against a directory
    @Test
    void aSchemeOfTheRunTimeNamesOneFileOfItsOwn() {
        assertEquals("/micronaut-java/jakarta.inject.mjs", modules.parsePath("/app/java:jakarta.inject").toString());
        assertEquals("/micronaut-console/shop.orders.mjs", modules.parsePath("micronaut-console:shop.orders").toString());
        // a name that is part of another, and a name that is a path, are paths as any other, which name no module
        assertEquals("/app/notjava:jakarta.inject", modules.parsePath("/app/notjava:jakarta.inject").toString());
        assertEquals("java:../app/shelf", modules.parsePath("java:../app/shelf").toString());
        assertEquals("micronaut-console:..", modules.parsePath("micronaut-console:..").toString());
        assertThrows(UnsupportedOperationException.class, () -> modules.parsePath(URI.create("micronaut-console:a/b")));
        // a NUL is in no path
        assertThrows(java.nio.file.InvalidPathException.class, () -> modules.parsePath("/app/shelf\0.js"));
    }

    // What the run time writes into a module as a string of JavaScript ends neither the string nor its line
    @Test
    void whatIsQuotedStaysAString() {
        assertEquals("\"a\\\"b\\\\c\\nd\\re\\u2028f\\u2029g\\u0000\"", JsModuleFileSystem.quote("a\"b\\c\nd\re f g\0"));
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

    @Test
    void onlyTheBareNameIsTheHelperModule() throws Exception {
        assertEquals("/micronaut-java/micronaut-helpers.mjs", modules.parsePath("micronaut").toString());
        // a package of a scope, and a path of the application, that end with the name are themselves
        assertEquals("@scope/micronaut", modules.parsePath("@scope/micronaut").toString());
        assertEquals("/app/micronaut", modules.parsePath("/app/micronaut").toString());

        modules.module("/node_modules/@scope/micronaut/index.js", "export const own = 'the package';")
            .packageImport("@scope/micronaut", "/node_modules/@scope/micronaut/index.js")
            .module("/app/micronaut.js", "export const local = 'the application';")
            .module("/app/lib/micronaut/index.js", "export const directory = 'a directory';")
            .module("/app/uses.js", """
                import { annotation } from "micronaut";
                import { own } from "@scope/micronaut";
                import { local } from "./micronaut";
                import { directory } from "./lib/micronaut";
                export class Uses { run() { return [typeof annotation, own, local, directory].join(", "); } }
                """);
        Engine engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        EventLoopGroup netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try (JsEventLoopGroup group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null)) {
            assertEquals("function, the package, the application, a directory", new JsBean(group, "/app/uses.js", "Uses").call("run", Value::asString));
        } finally {
            netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
            engine.close();
        }
    }

    @Test
    void aModuleIsReadFromAClassPathWhoseNamesAnAddressEncodes(@TempDir Path temporary) throws IOException {
        // the root of the class path and the path of a module both have names that are written otherwise in a URL
        Path root = Files.createDirectories(temporary.resolve("class path"));
        Path written = Files.createDirectories(root.resolve("META-INF/micronaut/typescript/modules/app/my shelf"));
        Files.writeString(written.resolve("books.js"), "export const books = 1;");
        Files.writeString(written.resolve("café 100%25.js"), "export const menu = 2;");
        Files.writeString(written.resolveSibling("plain.js"), "export const plain = 3;");

        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, null)) {
            JsModuleFileSystem ofClassPath = JsModuleFileSystem.ofClassPath(loader);

            assertEquals("export const plain = 3;", read(ofClassPath, ofClassPath.parsePath("/app/plain.js")));
            assertEquals("export const books = 1;", read(ofClassPath, ofClassPath.parsePath("/app/my shelf/books.js")));
            assertEquals("export const menu = 2;", read(ofClassPath, ofClassPath.parsePath("/app/my shelf/café 100%25.js")));
            // an import without the extension finds it as well
            assertEquals("/app/my shelf/books.js", ofClassPath.toRealPath(ofClassPath.parsePath("/app/my shelf/books")).toString());
            assertThrows(NoSuchFileException.class, () -> read(ofClassPath, ofClassPath.parsePath("/app/my%20shelf/books.js")));
        }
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
