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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses command-line arguments for {@link TypeScriptCompile#main(String[])}.
 */
@Internal
final class TypeScriptCompileArgs {

    private TypeScriptCompileArgs() {
    }

    static Options parse(String[] args) {
        Map<String, String> named = new LinkedHashMap<>();
        List<String> options = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("-A")) {
                options.add(args[i]);
            } else if (args[i].startsWith("--") && i + 1 < args.length) {
                named.put(args[i].substring(2), args[++i]);
            } else {
                fail("Unexpected argument: " + args[i]);
            }
        }
        return new Options(named, options);
    }

    static String usage() {
        return "Usage: TypeScriptCompile --tsc <path> --sources <paths> --classpath <paths> --output <dir> --work <dir>"
            + " [--packages <prefixes>] [--node-modules <dir>] [--name <pkg>] [--tests-in <dir>]"
            + " [--documentation <paths>] [--incremental <bool>] [--source-maps <bool>] [-A<option>=<value>...]";
    }

    static List<Path> paths(String list) {
        return entries(list, File.pathSeparator).stream().map(Path::of).toList();
    }

    // The entries of a list, without the empty ones
    static List<String> entries(String list, String separator) {
        List<String> entries = new ArrayList<>();
        int start = 0;
        while (start <= list.length()) {
            int end = list.indexOf(separator, start);
            String entry = (end < 0 ? list.substring(start) : list.substring(start, end)).trim();
            if (!entry.isEmpty()) {
                entries.add(entry);
            }
            if (end < 0) {
                break;
            }
            start = end + separator.length();
        }
        return entries;
    }

    private static String required(Map<String, String> named, String name) {
        String value = named.get(name);
        if (value == null) {
            System.err.println("Missing argument: --" + name);
            System.exit(2);
            return "";
        }
        return value;
    }

    private static void fail(String message) {
        System.err.println(message);
        System.exit(2);
    }

    /**
     * Parsed command-line options for {@link TypeScriptCompile}.
     */
    static final class Options {

        private final Path tsc;
        private final List<Path> sourceDirectories;
        private final List<Path> classpath;
        private final Path output;
        private final Path work;
        private final List<String> packages;
        private final List<String> processorOptions;
        private final @Nullable Path nodeModules;
        private final @Nullable String name;
        private final @Nullable Path testsIn;
        private final @Nullable List<Path> documentation;
        private final boolean incremental;
        private final boolean sourceMaps;

        private Options(Map<String, String> named, List<String> processorOptions) {
            String packagesArg = named.get("packages");
            this.tsc = Path.of(required(named, "tsc"));
            this.sourceDirectories = paths(required(named, "sources"));
            this.classpath = paths(required(named, "classpath"));
            this.output = Path.of(required(named, "output"));
            this.work = Path.of(required(named, "work"));
            this.packages = packagesArg == null ? TypeScriptCompile.DEFAULT_PACKAGES : entries(packagesArg, ",");
            this.processorOptions = List.copyOf(processorOptions);
            String nodeModulesArg = named.get("node-modules");
            this.nodeModules = nodeModulesArg == null ? null : Path.of(nodeModulesArg);
            this.name = named.get("name");
            String testsInArg = named.get("tests-in");
            this.testsIn = testsInArg == null ? null : Path.of(testsInArg);
            String documentationArg = named.get("documentation");
            this.documentation = documentationArg == null ? null : paths(documentationArg);
            this.incremental = Boolean.parseBoolean(named.get("incremental"));
            this.sourceMaps = Boolean.parseBoolean(named.get("source-maps"));
        }

        TypeScriptCompile toCompile() {
            TypeScriptCompile compile = new TypeScriptCompile(tsc, sourceDirectories, classpath, output, work, packages, processorOptions);
            if (nodeModules != null) {
                compile.nodeModules(nodeModules);
            }
            if (name != null) {
                compile.name(name);
            }
            if (testsIn != null) {
                compile.testsIn(testsIn);
            }
            if (documentation != null) {
                compile.documentation(documentation);
            }
            compile.incremental(incremental);
            compile.sourceMaps(sourceMaps);
            return compile;
        }
    }
}
