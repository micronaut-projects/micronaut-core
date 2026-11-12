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
 * <p>A first version, for packages installed flat: a package nested below another, which is how two versions of
 * one package are installed, is not looked for.</p>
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
    // The conditions of an export that select a module to import, in the order they are tried
    private static final List<String> CONDITIONS = List.of("import", "module", "default");

    private final Map<String, Path> files = new LinkedHashMap<>();
    private final Map<String, String> imports = new LinkedHashMap<>();
    private final List<String> leftOut = new java.util.ArrayList<>();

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
                Path manifest = directory.resolve("package.json");
                if (!Files.isRegularFile(manifest)) {
                    read.leftOut.add(name + ": not installed in " + nodeModules);
                    continue;
                }
                JsonNode description = JsonMapper.createDefault().readValue(Files.readAllBytes(manifest), Argument.of(JsonNode.class));
                if (description == null) {
                    continue;
                }
                read.add(name, directory, description);
                JsonNode dependencies = description.get("dependencies");
                if (dependencies != null && dependencies.isObject()) {
                    dependencies.entries().forEach(dependency -> pending.add(dependency.getKey()));
                }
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

    private void add(String name, Path directory, JsonNode description) throws IOException {
        boolean module = "module".equals(text(description.get("type")));
        Map<String, String> entries = new LinkedHashMap<>();
        JsonNode exports = description.get("exports");
        if (exports != null && exports.isObject() && exports.entries().iterator().hasNext() && exports.entries().iterator().next().getKey().startsWith(".")) {
            for (Map.Entry<String, JsonNode> export : exports.entries()) {
                // a pattern stands for files that are named in full by whoever imports them
                if (!export.getKey().contains("*")) {
                    String target = target(export.getValue());
                    if (target != null) {
                        entries.put(export.getKey().equals(".") ? name : name + export.getKey().substring(1), target);
                    }
                }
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
            if (Files.isRegularFile(file) && isModule(file, module)) {
                imports.put(entry.getKey(), ROOT + name + "/" + directory.relativize(file).toString().replace('\\', '/'));
                taken++;
            }
        }
        if (taken == 0) {
            leftOut.add(name + ": no entry in the ECMAScript module format");
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                Path relative = directory.relativize(file);
                if (!relative.startsWith("node_modules") && isModule(file, module)) {
                    files.put(ROOT + name + "/" + relative.toString().replace('\\', '/'), file);
                }
            }
        }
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
