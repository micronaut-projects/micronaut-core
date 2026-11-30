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
package io.micronaut.typescript.compiler.api;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The syntax tables of one compiler release: the number of every syntax kind, and for the kinds with named children
 * the order of their child properties. Both are generated from the compiler's own sources, because the numbers
 * change between releases.
 */
@Experimental
@Internal
public final class TscSyntax {

    private static final String[] NO_PROPERTIES = new String[0];
    // the tables of each release, read once: a compiler of the release is started for many compilations
    private static final Map<String, TscSyntax> BY_VERSION = new ConcurrentHashMap<>();

    private final Map<String, Integer> kindsByName = new HashMap<>();
    private final Map<Integer, String> namesByKind = new HashMap<>();
    private final Map<Integer, String[]> childProperties = new HashMap<>();

    private TscSyntax(String version) {
        Properties kinds = load(version, "syntax-kinds.properties");
        for (String name : kinds.stringPropertyNames()) {
            int kind = Integer.parseInt(kinds.getProperty(name));
            kindsByName.put(name, kind);
            // Markers such as FirstKeyword share the number of the kind they point at
            if (!name.startsWith("First") && !name.startsWith("Last")) {
                namesByKind.put(kind, name);
            }
        }
        Properties children = load(version, "child-properties.properties");
        for (String name : children.stringPropertyNames()) {
            childProperties.put(kind(name), children.getProperty(name).split(",", -1));
        }
    }

    /**
     * @param version The compiler release, for example {@code 7.1.0-beta}
     * @return The syntax tables of that release
     */
    public static TscSyntax forVersion(String version) {
        return BY_VERSION.computeIfAbsent(version, TscSyntax::new);
    }

    /**
     * @param name The name of a syntax kind, for example {@code ClassDeclaration}
     * @return Its number in this release
     */
    public int kind(String name) {
        Integer kind = kindsByName.get(name);
        if (kind == null) {
            throw new IllegalArgumentException("Unknown syntax kind: " + name);
        }
        return kind;
    }

    /**
     * @param kind The number of a syntax kind
     * @return Its name, or null if this release has no such kind
     */
    public @Nullable String name(int kind) {
        return namesByKind.get(kind);
    }

    /**
     * @param kind The number of a syntax kind
     * @return The names of its child properties in visitor order, empty if its children are not named
     */
    public String[] childProperties(int kind) {
        return childProperties.getOrDefault(kind, NO_PROPERTIES);
    }

    private static Properties load(String version, String name) {
        String resource = "tsc-" + version + "/" + name;
        try (InputStream stream = TscSyntax.class.getResourceAsStream(resource)) {
            if (stream == null) {
                throw new IllegalArgumentException("No syntax tables for TypeScript " + version + " (" + resource + ")");
            }
            Properties properties = new Properties();
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return properties;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
