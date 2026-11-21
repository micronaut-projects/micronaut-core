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

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads npm packages from a {@code node_modules} directory into what the run time loads: the JavaScript modules of
 * each package, and for every name a package can be imported by the module that answers it.
 *
 * <p>The run time resolves nothing itself. Which file {@code import … from "chai"} or
 * {@code "@vitest/utils/error"} means is decided here, from the {@code exports} of the package or, where it has
 * none, from its {@code module} or {@code main}. Only modules in the ECMAScript format are taken: a package in the
 * CommonJS format is reported and left out, since the run time has no {@code require}.</p>
 *
 * <p>A package installed below another, which is how npm installs a version of a package that differs from the one
 * at the top, is reported and left out: the loader of the run time is told the name of a package, and not which
 * module imports it, so a name stands for one module for all of them. A pattern of the {@code exports} of a package stands for every file it
 * matches, and an export that is {@code null} hides what it matches.</p>
 */
@Experimental
public final class NpmPackages {

    /**
     * Where the run time looks for the names packages are imported by: a line for each, the name and the path of
     * its module.
     */
    public static final String IMPORTS = "META-INF/micronaut/typescript/package.imports";

    private static final String MODULES = "META-INF/micronaut/typescript/modules";
    private static final String ROOT = "/node_modules/";
    private static final String NODE_MODULES = "node_modules";
    // The conditions of an export that select a module to import, in the order they are tried
    private static final List<String> CONDITIONS = List.of("import", "module", "default");

    private final Map<String, Path> files = new LinkedHashMap<>();
    private final Map<String, String> imports = new LinkedHashMap<>();
    private final List<String> leftOut = new ArrayList<>();

    private NpmPackages() {
    }

    /**
     * Reads packages and the packages they depend on.
     *
     * @param nodeModules The {@code node_modules} directory
     * @param packages The names of the packages
     * @return The modules and the names they are imported by
     */
    public static NpmPackages read(Path nodeModules, List<String> packages) {
        NpmPackages read = new NpmPackages();
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>(packages);
        try {
            while (!pending.isEmpty()) {
                String name = pending.removeFirst();
                // declarations are for the compiler, and the run time has nothing to load from them
                if (!seen.add(name) || name.startsWith("@types/")) {
                    continue;
                }
                Path directory = nodeModules.resolve(name);
                JsonNode description = manifest(directory);
                if (description == null) {
                    read.leftOut.add(name + ": not installed in " + nodeModules);
                    continue;
                }
                String base = ROOT + name + "/";
                read.add(name, directory, description, base);
                read.nested(name, directory, nodeModules);
                pending.addAll(dependencies(description));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read the packages of " + nodeModules, e);
        }
        return read;
    }

    /**
     * @return The modules by the path the run time loads them from, each with the file that holds it
     */
    public Map<String, Path> files() {
        return files;
    }

    /**
     * @return The path of the module that answers each name a package can be imported by
     */
    public Map<String, String> imports() {
        return imports;
    }

    /**
     * @return What was not taken, each with the reason
     */
    public List<String> leftOut() {
        return leftOut;
    }

    /**
     * Writes the modules and the names they are imported by where the run time finds them on a class path.
     *
     * @param output A directory of the class path
     * @throws IOException If a file cannot be written
     */
    public void writeTo(Path output) throws IOException {
        for (Map.Entry<String, Path> file : files.entrySet()) {
            Path target = output.resolve(MODULES + file.getKey());
            Files.createDirectories(target.getParent());
            Files.copy(file.getValue(), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        StringBuilder lines = new StringBuilder();
        imports.forEach((name, path) -> lines.append(name).append(' ').append(path).append('\n'));
        Path target = output.resolve(IMPORTS);
        Files.createDirectories(target.getParent());
        Files.writeString(target, lines);
    }

    /**
     * Writes packages to a directory of a class path. The arguments are the {@code node_modules} directory, the
     * directory to write to, and the names of the packages.
     *
     * @param args The arguments
     * @throws IOException If a file cannot be written
     */
    public static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("Expected: <node_modules> <output> <package>...");
            System.exit(2);
        }
        NpmPackages packages = read(Path.of(args[0]), List.of(args).subList(2, args.length));
        packages.writeTo(Path.of(args[1]));
        packages.leftOut().forEach(reason -> System.err.println("Left out " + reason));
    }

    // The packages installed in the node_modules directory of a package, each a version that package needs and that
    // differs from the one at the top. The run time cannot give it to that package alone, so it is named, with the
    // one the package is given instead.
    private void nested(String name, Path directory, Path nodeModules) throws IOException {
        Path below = directory.resolve(NODE_MODULES);
        if (!Files.isDirectory(below)) {
            return;
        }
        for (String nested : installed(below)) {
            JsonNode description = manifest(below.resolve(nested));
            if (description == null || nested.startsWith("@types/")) {
                continue;
            }
            String version = text(description.get("version"));
            JsonNode top = manifest(nodeModules.resolve(nested));
            String given = top == null ? "none, since none is installed at the top"
                : "the one installed at the top" + (text(top.get("version")) == null ? "" : ", " + text(top.get("version")));
            leftOut.add(nested + (version == null ? "" : " " + version) + ", installed below " + name
                + ": a package is imported by its name alone, so " + name + " is given " + given);
        }
    }

    // The names of the packages of a node_modules directory, those of a scope included
    private static List<String> installed(Path nodeModules) throws IOException {
        List<String> names = new ArrayList<>();
        try (Stream<Path> entries = Files.list(nodeModules)) {
            for (Path entry : entries.sorted().toList()) {
                String name = entry.getFileName().toString();
                if (name.startsWith(".") || !Files.isDirectory(entry)) {
                    continue;
                }
                if (name.startsWith("@")) {
                    try (Stream<Path> scoped = Files.list(entry)) {
                        scoped.filter(Files::isDirectory).sorted().forEach(inner -> names.add(name + "/" + inner.getFileName()));
                    }
                } else {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private static @Nullable JsonNode manifest(Path directory) throws IOException {
        Path manifest = directory.resolve("package.json");
        if (!Files.isRegularFile(manifest)) {
            return null;
        }
        return JsonMapper.createDefault().readValue(Files.readAllBytes(manifest), Argument.of(JsonNode.class));
    }

    private static List<String> dependencies(JsonNode description) {
        List<String> names = new ArrayList<>();
        JsonNode dependencies = description.get("dependencies");
        if (dependencies != null && dependencies.isObject()) {
            dependencies.entries().forEach(dependency -> names.add(dependency.getKey()));
        }
        return names;
    }

    private void add(String name, Path directory, JsonNode description, String base) throws IOException {
        boolean module = "module".equals(text(description.get("type")));
        List<String> moduleFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                Path relative = directory.relativize(file);
                if (!relative.startsWith(NODE_MODULES) && isModule(file, module)) {
                    moduleFiles.add(relative.toString().replace('\\', '/'));
                }
            }
        }
        Map<String, String> entries = new LinkedHashMap<>();
        JsonNode exports = description.get("exports");
        if (exports != null && exports.isObject() && exports.entries().iterator().hasNext() && exports.entries().iterator().next().getKey().startsWith(".")) {
            List<Map.Entry<String, JsonNode>> patterns = new ArrayList<>();
            List<String> hidden = new ArrayList<>();
            for (Map.Entry<String, JsonNode> export : exports.entries()) {
                if (export.getValue().isNull()) {
                    hidden.add(export.getKey());
                } else if (export.getKey().contains("*")) {
                    patterns.add(export);
                } else {
                    String target = target(export.getValue());
                    if (target != null && !isHidden(export.getKey(), hidden)) {
                        entries.put(export.getKey().equals(".") ? name : name + export.getKey().substring(1), target);
                    }
                }
            }
            // A pattern stands for every file it matches, and a name named in full, or by a pattern that says more
            // before its *, comes first, as Node.js matches them
            patterns.sort((left, right) -> Integer.compare(right.getKey().indexOf('*'), left.getKey().indexOf('*')));
            for (Map.Entry<String, JsonNode> pattern : patterns) {
                expand(name, pattern.getKey(), target(pattern.getValue()), moduleFiles, hidden, entries);
            }
        } else {
            String target = exports != null ? target(exports) : null;
            if (target == null) {
                target = text(description.get("module"));
            }
            if (target == null) {
                target = text(description.get("main"));
            }
            entries.put(name, target == null ? "index.js" : target);
        }
        int taken = 0;
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            Path file = directory.resolve(entry.getValue()).normalize();
            if (file.startsWith(directory) && Files.isRegularFile(file) && isModule(file, module)) {
                imports.put(entry.getKey(), base + directory.relativize(file).toString().replace('\\', '/'));
                taken++;
            }
        }
        if (taken == 0) {
            leftOut.add(name + ": no entry in the ECMAScript module format");
            return;
        }
        for (String file : moduleFiles) {
            files.put(base + file, directory.resolve(file));
        }
    }

    // The names an export pattern such as "./utils/*": "./dist/utils/*.js" stands for: one for each module of the
    // package its target matches, with what the * matched in place of the * of the name
    private static void expand(String name, String key, @Nullable String target, List<String> moduleFiles, List<String> hidden,
                               Map<String, String> entries) {
        if (target == null || target.indexOf('*') < 0) {
            return;
        }
        int star = target.indexOf('*');
        String keyPrefix = key.substring(1, key.indexOf('*'));
        String keySuffix = key.substring(key.indexOf('*') + 1);
        String targetPrefix = target.substring(target.startsWith("./") ? 2 : 0, star);
        String targetSuffix = target.substring(star + 1);
        for (String file : moduleFiles) {
            if (file.length() >= targetPrefix.length() + targetSuffix.length() && file.startsWith(targetPrefix) && file.endsWith(targetSuffix)) {
                String matched = file.substring(targetPrefix.length(), file.length() - targetSuffix.length());
                String subpath = "." + keyPrefix + matched + keySuffix;
                if (!isHidden(subpath, hidden)) {
                    entries.putIfAbsent(name + subpath.substring(1), file);
                }
            }
        }
    }

    // Whether an export that is null, named in full or as a pattern, hides a subpath of the package
    private static boolean isHidden(String subpath, List<String> hidden) {
        for (String key : hidden) {
            int star = key.indexOf('*');
            if (star < 0 ? key.equals(subpath)
                : subpath.length() >= key.length() - 1 && subpath.startsWith(key.substring(0, star)) && subpath.endsWith(key.substring(star + 1))) {
                return true;
            }
        }
        return false;
    }

    // What an export stands for: a file, the first of the conditions that selects one, or the first of a list of
    // alternatives that does
    private static @Nullable String target(JsonNode export) {
        if (export.isString()) {
            return export.getStringValue();
        }
        if (export.isArray()) {
            for (JsonNode alternative : export.values()) {
                String target = target(alternative);
                if (target != null) {
                    return target;
                }
            }
            return null;
        }
        if (export.isObject()) {
            for (String condition : CONDITIONS) {
                JsonNode selected = export.get(condition);
                String target = selected == null ? null : target(selected);
                if (target != null) {
                    return target;
                }
            }
        }
        return null;
    }

    // Whether a file is a module the run time can import: .mjs always, .js where the package says its files are
    private static boolean isModule(Path file, boolean modulePackage) {
        String name = file.getFileName().toString();
        return name.endsWith(".mjs") || modulePackage && name.endsWith(".js");
    }

    private static @Nullable String text(@Nullable JsonNode node) {
        return node != null && node.isString() ? node.getStringValue() : null;
    }
}
