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

import io.micronaut.typescript.typings.NodeTypings;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds what the modules of an application import by a name that no module answers when the application runs. The
 * TypeScript compiler looks for declarations, which a package may have for what the build cannot give the run time,
 * which {@code @types/node} has for every module of Node.js, and which a package of declarations has for a package that
 * is not installed.
 */
final class ApplicationImports {

    private static final String MODULES = "META-INF/micronaut/typescript/modules/";

    private final List<Path> sourceDirectories;
    private final @Nullable Path nodeModules;
    // the names whose modules the compiler finds itself: that of the application and those of its libraries
    private final Set<String> known;
    private final List<Path> classpath;
    // the names of the modules of each package that was asked for, or null where the package is not installed
    private final Map<String, @Nullable Set<String>> packages = new HashMap<>();
    private @Nullable Set<String> kept;

    /**
     * @param sourceDirectories The directories of the sources
     * @param nodeModules The {@code node_modules} directory of the application, or null
     * @param known The names the modules of the application and of its libraries are imported by, which the compiler
     *     has looked up
     * @param classpath The class path, whose libraries have modules too
     */
    ApplicationImports(List<Path> sourceDirectories, @Nullable Path nodeModules, Set<String> known, List<Path> classpath) {
        this.sourceDirectories = sourceDirectories;
        this.nodeModules = nodeModules;
        this.known = known;
        this.classpath = classpath;
    }

    /**
     * @param javaScript The emitted modules, by the path they are imported by
     * @param messages Receives an error for each import that fails when its module is loaded, and a warning for one the
     *     module makes with {@code import()}, which it may never come to, and for one that something else may answer
     * @return Whether there was no error
     * @throws IOException If a package or the class path cannot be read
     */
    boolean check(Map<String, String> javaScript, Consumer<String> messages) throws IOException {
        boolean found = false;
        for (Map.Entry<String, String> module : javaScript.entrySet()) {
            // by the name, whether the module imports it with import() alone
            Map<String, Boolean> names = new LinkedHashMap<>();
            JavaScriptCode code = null;
            Matcher imported = NpmPackages.IMPORTED.matcher(module.getValue());
            while (imported.find()) {
                String specifier = imported.group(3);
                if (!isPackageName(specifier)) {
                    continue;
                }
                if (code == null) {
                    code = JavaScriptCode.read(module.getValue());
                }
                if (!code.isQuoted(imported.start()) && code.text().startsWith(imported.group(), imported.start())) {
                    names.merge(specifier, imported.group(1).indexOf('(') >= 0, Boolean::logicalAnd);
                }
            }
            for (Map.Entry<String, Boolean> specifier : names.entrySet()) {
                Missing missing = missing(specifier.getKey());
                String place = missing == null ? null : place(module.getKey(), specifier.getKey());
                if (missing == null || place == null) {
                    continue;
                }
                boolean fails = missing.certain() && !specifier.getValue();
                found |= fails;
                messages.accept((fails ? "" : TypeScriptCompile.WARNING_PREFIX) + place + ": " + missing.message()
                    + (specifier.getValue() ? ". The import fails if the module makes it" : ". The module fails when it is loaded"));
            }
        }
        return !found;
    }

    // Whether a name is that of a package or of a module of Node.js that the run time does not have, and not a path, a
    // module of Java or one of the run time
    private boolean isPackageName(String specifier) {
        return !specifier.startsWith(".") && !specifier.startsWith("/") && (specifier.indexOf(':') < 0 || specifier.startsWith("node:"))
            && !specifier.equals(NpmPackages.HELPER_MODULE) && NodeTypings.module(specifier) == null
            && known.stream().noneMatch(name -> specifier.equals(name) || specifier.startsWith(name + "/"));
    }

    // Why no module answers a name, or null where one does
    private @Nullable Missing missing(String specifier) throws IOException {
        String pkg = NpmPackages.packageNamed(specifier);
        Path installed = nodeModules;
        Set<String> names = null;
        // a name with a scheme is no directory, and on Windows not even a path
        if (installed != null && specifier.indexOf(':') < 0) {
            if (!packages.containsKey(pkg)) {
                packages.put(pkg, NpmPackages.names(installed, pkg));
            }
            names = packages.get(pkg);
        }
        if (names != null && names.contains(specifier)) {
            return null;
        }
        boolean ofNode = names == null && NodeBuiltIns.isAbsent(specifier);
        // with no directory of packages nothing is known of them. The class path is read last, for a name that is
        // about to be told of
        if (names == null && !ofNode && installed == null || isKept(specifier)) {
            return null;
        }
        String cannot = "Cannot find module '" + specifier + "' at run time: ";
        if (names != null) {
            return new Missing(cannot + "the package " + pkg + " has no such module that the build can give the run time", true);
        }
        if (ofNode) {
            return new Missing(cannot + "it is a module of Node.js, of which the run time has " + String.join(", ", NodeTypings.MODULES.stream().sorted().toList())
                + ". Use " + NodeBuiltIns.insteadOf(NodeBuiltIns.module(specifier)) + " instead", true);
        }
        // where declarations alone are installed there is nothing to load, and a module that the sources declare may be
        // one the application brings another way
        boolean declared = installed != null && Files.isDirectory(installed.resolve("@types").resolve(pkg.startsWith("@") ? pkg.substring(1).replace("/", "__") : pkg));
        return new Missing(cannot + "the package " + pkg + " is not installed in " + installed, declared);
    }

    // Whether the class path has a module of the name: one that a library names, or one at the path the name is
    private boolean isKept(String specifier) throws IOException {
        Set<String> names = kept;
        if (names == null) {
            names = new HashSet<>();
            for (Path entry : classpath) {
                read(entry, NpmPackages.IMPORTS_FILE).lines().map(line -> line.strip().split(" ", 2)[0]).forEach(names::add);
            }
            kept = names;
        }
        if (names.contains(specifier)) {
            return true;
        }
        for (Path entry : classpath) {
            if (!read(entry, MODULES + specifier + ".js").isEmpty() || !read(entry, MODULES + specifier).isEmpty()) {
                return true;
            }
        }
        for (Path directory : sourceDirectories) {
            if (Files.isRegularFile(directory.resolve(specifier + ".ts"))) {
                return true;
            }
        }
        return false;
    }

    // A file of an entry of the class path, or nothing where the entry has none
    private static String read(Path entry, String file) throws IOException {
        if (Files.isDirectory(entry)) {
            Path found = entry.resolve(file);
            return Files.isRegularFile(found) ? new String(Files.readAllBytes(found), StandardCharsets.UTF_8) : "";
        }
        if (!Files.isRegularFile(entry) || !entry.toString().endsWith(".jar")) {
            return "";
        }
        try (ZipFile jar = new ZipFile(entry.toFile())) {
            ZipEntry found = jar.getEntry(file);
            if (found == null) {
                return "";
            }
            try (InputStream content = jar.getInputStream(found)) {
                return new String(content.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    // The file of the source of a module, with the line and the column of a name it imports, as the TypeScript compiler
    // names a place. Null where the source does not import it, and the build wrote the import
    private @Nullable String place(String module, String specifier) throws IOException {
        String path = module.substring(1).replaceFirst("\\.js$", ".ts");
        for (Path directory : sourceDirectories) {
            Path file = directory.resolve(path);
            if (!Files.isRegularFile(file)) {
                continue;
            }
            String source = Files.readString(file);
            JavaScriptCode code = JavaScriptCode.read(source);
            Matcher imported = NpmPackages.IMPORTED.matcher(code.text());
            while (imported.find()) {
                if (imported.group(3).equals(specifier) && !code.isQuoted(imported.start())) {
                    // the place of the quote before the name
                    String before = source.substring(0, imported.start(2));
                    int line = (int) before.chars().filter(c -> c == '\n').count() + 1;
                    return file.toAbsolutePath().normalize() + "(" + line + "," + (before.length() - before.lastIndexOf('\n')) + ")";
                }
            }
        }
        return null;
    }

    /**
     * Why no module answers a name.
     *
     * @param message What is said of it
     * @param certain Whether nothing else can answer it
     */
    private record Missing(String message, boolean certain) {
    }
}
