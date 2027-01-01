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
package io.micronaut.build.internal.typescript;

import groovy.json.JsonSlurper;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The versions that {@code .github/typescript/package.json} pins. It is the one place that says which TypeScript
 * compiler the build is written for: Renovate updates it and its lock, and the build takes the version of the compiler
 * from it for the code that drives the compiler and for the guide.
 */
public final class TypeScriptToolVersions {

    /**
     * The file that pins the tools, from the root of the build.
     */
    public static final String PACKAGE_FILE = ".github/typescript/package.json";

    private final Map<String, String> dependencies;

    private TypeScriptToolVersions(Map<String, String> dependencies) {
        this.dependencies = dependencies;
    }

    /**
     * @param file A {@code package.json}
     * @return The versions of its dependencies and optional dependencies
     */
    public static TypeScriptToolVersions read(File file) {
        Object json = new JsonSlurper().parse(file);
        if (!(json instanceof Map<?, ?> manifest)) {
            throw new IllegalArgumentException(file + " is no package.json");
        }
        return new TypeScriptToolVersions(dependencies(manifest));
    }

    /**
     * @param lock A {@code package-lock.json}
     * @return The versions its entry for the project pins, which npm writes from the {@code package.json} it locked
     */
    public static TypeScriptToolVersions ofLock(File lock) {
        Object json = new JsonSlurper().parse(lock);
        if (!(json instanceof Map<?, ?> root) || !(root.get("packages") instanceof Map<?, ?> packages)
            || !(packages.get("") instanceof Map<?, ?> project)) {
            throw new IllegalArgumentException(lock + " has no entry for the project");
        }
        return new TypeScriptToolVersions(dependencies(project));
    }

    /**
     * @return The name and version of every dependency, sorted by name
     */
    public Map<String, String> dependencies() {
        return dependencies;
    }

    /**
     * @return The version of the TypeScript compiler, which the packages of every platform pin alike
     * @throws IllegalArgumentException If there is no package of the compiler, or two pin different versions
     */
    public String compiler() {
        Map<String, String> compilers = new LinkedHashMap<>();
        dependencies.forEach((name, version) -> {
            if (name.startsWith(NpmLock.COMPILER_PREFIX)) {
                compilers.put(name, version);
            }
        });
        if (compilers.isEmpty()) {
            throw new IllegalArgumentException("No package of the TypeScript compiler, " + NpmLock.COMPILER_PREFIX + "<os>-<cpu>, is pinned");
        }
        if (new TreeSet<>(compilers.values()).size() > 1) {
            throw new IllegalArgumentException("The packages of the TypeScript compiler pin different versions, where one compiler is built for "
                + "each platform from one release: " + compilers);
        }
        return compilers.values().iterator().next();
    }

    private static Map<String, String> dependencies(Map<?, ?> manifest) {
        Map<String, String> all = new TreeMap<>();
        for (String key : new String[] {"dependencies", "optionalDependencies"}) {
            if (manifest.get(key) instanceof Map<?, ?> entries) {
                entries.forEach((name, version) -> all.put(String.valueOf(name), String.valueOf(version)));
            }
        }
        return all;
    }
}
