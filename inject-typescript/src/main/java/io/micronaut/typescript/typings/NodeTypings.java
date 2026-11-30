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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * The declarations of what the run time has of Node.js: the {@code process} it defines, and the modules
 * {@code node:events}, {@code node:buffer}, {@code node:path}, {@code node:util} and {@code node:assert}, each by
 * its bare name too. They are written by hand, and say no more than the run time has.
 *
 * <p>A project that depends on {@code @types/node} itself is not given them: the two declare the same names. Its
 * sources then name the package themselves, with {@code /// <reference types="node" />}, and are checked against
 * all of Node.js, most of which is not there when they run. A project that has the package installed only because a
 * package it depends on needs it is given them: the configuration names no types, so the package is not read unless
 * the declarations of a package that is imported name it, and a source that imports a module the run time does not
 * have is otherwise told so.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class NodeTypings {

    /**
     * The file the declarations are written to.
     */
    public static final String FILE = "micronaut-node.d.ts";

    /**
     * The modules of Node.js the run time has, by the names they are imported by without the {@code node:} scheme.
     */
    public static final Set<String> MODULES = Set.of("async_hooks", "events", "buffer", "path", "path/posix", "util", "assert", "assert/strict");

    private static final String SCHEME = "node:";
    private static final String NODE_TYPES = "@types/node";
    // where package.json names what the project depends on
    private static final List<String> DEPENDENCIES = List.of("dependencies", "devDependencies", "peerDependencies", "optionalDependencies");

    private NodeTypings() {
    }

    /**
     * Writes the declarations, or removes those a compilation before wrote where the project has declarations of
     * Node.js of its own.
     *
     * @param directory The directory, typically {@code .micronaut/types}
     * @param nodeModules The {@code node_modules} directory of the project, or null if it has none
     * @return Whether the declarations were written
     * @throws IOException If the file cannot be written
     */
    public static boolean writeTo(Path directory, @Nullable Path nodeModules) throws IOException {
        Path file = directory.resolve(FILE);
        if (nodeModules != null && Files.isDirectory(nodeModules.resolve(NODE_TYPES)) && dependsOnNodeTypes(nodeModules)) {
            Files.deleteIfExists(file);
            return false;
        }
        try (InputStream declarations = NodeTypings.class.getResourceAsStream(FILE)) {
            if (declarations == null) {
                throw new IOException("The declarations " + FILE + " are missing");
            }
            Files.createDirectories(directory);
            write(file, declarations.readAllBytes());
        }
        return true;
    }

    // Whether the project names the declarations of Node.js among its dependencies, where its package.json is beside the
    // node_modules directory. A project without one is taken to, as the package is there.
    private static boolean dependsOnNodeTypes(Path nodeModules) throws IOException {
        Path parent = nodeModules.toAbsolutePath().getParent();
        Path manifest = parent == null ? null : parent.resolve("package.json");
        if (manifest == null || !Files.isRegularFile(manifest)) {
            return true;
        }
        JsonNode description = JsonMapper.createDefault().readValue(Files.readAllBytes(manifest), Argument.of(JsonNode.class));
        for (String kind : DEPENDENCIES) {
            JsonNode dependencies = description == null ? null : description.get(kind);
            if (dependencies != null && dependencies.isObject() && dependencies.get(NODE_TYPES) != null) {
                return true;
            }
        }
        return false;
    }

    // Writes declarations that are the same for every compilation of a release, unless the file has them: they are
    // written once, and an editor that watches them is told of nothing after it
    static void write(Path file, byte[] bytes) throws IOException {
        if (!Files.isRegularFile(file) || Files.size(file) != bytes.length || !Arrays.equals(Files.readAllBytes(file), bytes)) {
            Files.write(file, bytes);
        }
    }

    /**
     * @param specifier What a source imports or requires
     * @return The specifier with the {@code node:} scheme if it names a module of Node.js the run time has, with
     *     the scheme or without it, and null otherwise
     */
    public static @Nullable String module(String specifier) {
        String name = specifier.startsWith(SCHEME) ? specifier.substring(SCHEME.length()) : specifier;
        return MODULES.contains(name) ? SCHEME + name : null;
    }
}
