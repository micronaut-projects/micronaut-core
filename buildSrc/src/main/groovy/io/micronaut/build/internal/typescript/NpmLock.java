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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What a {@code package-lock.json} of npm pins: the packages of a {@code node_modules} directory, each with the
 * address and the hash of its tarball.
 */
public final class NpmLock {

    /**
     * The registry the addresses of a lock start with.
     */
    public static final String REGISTRY = "https://registry.npmjs.org/";

    /**
     * What the name of a package of the TypeScript compiler starts with. The operating system and the processor
     * follow, and the executable is {@code lib/tsc} in the package.
     */
    public static final String COMPILER_PREFIX = "@typescript/typescript-";

    /**
     * What the name of a package of esbuild for a platform starts with, as {@code @esbuild/linux-x64}.
     */
    public static final String ESBUILD_PREFIX = "@esbuild/";

    private static final String NODE_MODULES = "node_modules/";
    // a version as semver writes it: numbers, and the names of a pre-release and of a build
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.+-]*");

    private final List<Package> packages;

    private NpmLock(List<Package> packages) {
        this.packages = List.copyOf(packages);
    }

    /**
     * @param file A {@code package-lock.json}, of lock file version 2 or 3
     * @return The lock
     */
    public static NpmLock read(File file) {
        Object json = new JsonSlurper().parse(file);
        if (!(json instanceof Map<?, ?> lock) || !(lock.get("packages") instanceof Map<?, ?> entries)) {
            throw new IllegalArgumentException(file + " has no 'packages': a lock of lockfileVersion 2 or 3 is expected");
        }
        List<Package> packages = new ArrayList<>();
        entries.forEach((key, value) -> {
            String path = (String) key;
            Map<?, ?> entry = (Map<?, ?>) value;
            // The first entry is the project. A link is a directory of the project, and a bundled package comes in
            // the tarball of another.
            if (!path.startsWith(NODE_MODULES) || Boolean.TRUE.equals(entry.get("link")) || Boolean.TRUE.equals(entry.get("inBundle"))) {
                return;
            }
            // a path names a directory below node_modules, by segments that are names
            if (path.contains("\\") || List.of(path.split("/", -1)).stream().anyMatch(segment -> segment.isEmpty() || segment.equals("..") || segment.equals("."))) {
                throw new IllegalArgumentException(file + " names a package outside node_modules: " + path);
            }
            if (!(entry.get("resolved") instanceof String resolved) || !(entry.get("integrity") instanceof String integrity)) {
                throw new IllegalArgumentException(file + " pins no tarball and hash for " + path);
            }
            // the version is part of the name of the file the tarball is kept in
            if (!(entry.get("version") instanceof String version)) {
                throw new IllegalArgumentException(file + " pins no version for " + path);
            }
            if (!VERSION.matcher(version).matches() || version.contains("..")) {
                throw new IllegalArgumentException(file + " pins " + path + " at a version that is none: " + version);
            }
            packages.add(new Package(
                path,
                path.substring(path.lastIndexOf(NODE_MODULES) + NODE_MODULES.length()),
                version,
                resolved,
                integrity,
                strings(entry.get("os")),
                strings(entry.get("cpu")),
                strings(entry.get("libc"))
            ));
        });
        return new NpmLock(packages);
    }

    /**
     * @return Every package of the lock, for every platform
     */
    public List<Package> packages() {
        return packages;
    }

    /**
     * @param platform A platform
     * @return The packages npm would install there
     */
    public List<Package> packagesFor(NpmPlatform platform) {
        return packages.stream().filter(platform::runs).toList();
    }

    /**
     * @param platform A platform
     * @return The package of the TypeScript compiler for it
     * @throws IllegalArgumentException If the lock has none
     */
    public Package compilerFor(NpmPlatform platform) {
        String name = COMPILER_PREFIX + platform.os() + "-" + platform.cpu();
        return packagesFor(platform).stream()
            .filter(pkg -> pkg.path().equals(NODE_MODULES + name))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("The lock has no TypeScript compiler for " + platform + ": "
                + name + " is not among " + packages.stream().map(Package::name).filter(n -> n.startsWith(COMPILER_PREFIX)).toList()));
    }

    private static List<String> strings(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return value == null ? List.of() : List.of(String.valueOf(value));
    }

    /**
     * A package of the lock.
     *
     * @param path Where it is installed, from the directory of the lock: {@code node_modules/chai}
     * @param name Its name: {@code chai}
     * @param version Its version
     * @param resolved The address of its tarball
     * @param integrity The hash of its tarball
     * @param os The operating systems it is for, empty for all
     * @param cpu The processors it is for, empty for all
     * @param libc The C libraries it is for, empty for all
     */
    public record Package(String path, String name, String version, String resolved, String integrity,
                          List<String> os, List<String> cpu, List<String> libc) {

        /**
         * @param registry The address of a registry, which takes the place of {@link NpmLock#REGISTRY}
         * @return The address of the tarball there
         */
        public String resolvedFrom(String registry) {
            if (!resolved.startsWith(REGISTRY)) {
                return resolved;
            }
            return (registry.endsWith("/") ? registry : registry + "/") + resolved.substring(REGISTRY.length());
        }

        /**
         * @return Where the package is installed, from the {@code node_modules} directory
         */
        public String directory() {
            return path.substring(NODE_MODULES.length());
        }

        /**
         * @return A file name for the tarball that no other package and version has
         */
        public String tarballName() {
            return name.replace('/', '+') + "-" + version + ".tgz";
        }
    }
}
