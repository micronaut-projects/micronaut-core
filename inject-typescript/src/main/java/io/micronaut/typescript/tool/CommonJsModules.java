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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes the files of a package in the CommonJS format as modules the run time can import.
 *
 * <p>The source of a file is run as it is, by a function that is given {@code exports}, {@code module} and
 * {@code require}, and in sloppy mode, which is what it was written for. It runs when something first asks for it and
 * not when it is imported, so files that require each other find what the other has exported so far, as in Node.js.
 * What a file requires is found in its source, as a literal, and imported by its module. Of the modules of Node.js
 * itself, the few the run time has are imported, as {@code events}, where no package of the name is installed. Another,
 * as {@code fs}, is not there: to require it fails, which a package may catch, and the build is told of the file that does.
 * A package of ECMAScript modules that a file requires is imported with the module of the file, whether the file comes to
 * require it or not, since nothing loads such a module at the place of a call. The build is told of a file that requires
 * one where it may never come to.</p>
 *
 * <p>An ECMAScript module imports a package through a module of its own, which runs the file: it has what the file
 * exports as its default export, and by the names found in the source, in the forms Node.js finds them by.</p>
 */
final class CommonJsModules {

    // require("name"), which neither follows a word nor a dot
    private static final Pattern REQUIRE = Pattern.compile("(?<![\\w$.])require\\s*\\(\\s*(?:\"([^\"\\n]+)\"|'([^'\\n]+)')\\s*\\)");
    private static final Pattern EXPORTED = Pattern.compile("(?<![\\w$.])(?:module\\s*\\.\\s*)?exports\\s*\\.\\s*([A-Za-z_$][\\w$]*)\\s*=(?![=>])");
    private static final Pattern DEFINED = Pattern.compile("Object\\s*\\.\\s*defineProperty\\s*\\(\\s*(?:module\\s*\\.\\s*)?exports\\s*,\\s*[\"']([A-Za-z_$][\\w$]*)[\"']");
    // what the TypeScript compiler writes for export * from, and a file that hands on another
    private static final Pattern HANDED_ON = Pattern.compile("(?:__exportStar\\s*\\(\\s*|__export\\s*\\(\\s*|(?<![\\w$.])module\\s*\\.\\s*exports\\s*=\\s*)require\\s*\\(\\s*[\"']([^\"'\\n]+)[\"']\\s*\\)");
    // where the object a file exports is written out, module.exports = { ... }, which may hold braces of its own
    private static final Pattern LITERAL = Pattern.compile("(?<![\\w$.])module\\s*\\.\\s*exports\\s*=\\s*\\{");
    private static final Pattern LITERAL_NAME = Pattern.compile("^\\s*(?:get\\s+)?[\"']?([A-Za-z_$][\\w$]*)[\"']?\\s*(?::|\\(|$)");
    private static final String JSON_ENDING = ".json";
    // a library of the machine, which Node.js loads as a module
    private static final String NATIVE_ENDING = ".node";
    private static final String JS_CASE = "        case ";
    private static final String JS_RETURN = ": return ";
    private static final List<String> FILE_ENDINGS = List.of("", ".js", ".cjs", JSON_ENDING);
    private static final List<String> INDEX_ENDINGS = List.of("/index.js", "/index.cjs", "/index.json");
    // the module an ECMAScript module imports, beside the one that holds the source
    private static final String FACADE = ".module.js";
    private static final Set<String> NOT_EXPORTED = Set.of("default", "__esModule");

    private final String packageName;
    private final Path directory;
    private final String base;
    private final Map<Path, String> sources = new HashMap<>();
    private final Map<Path, JavaScriptCode> codes = new HashMap<>();

    /**
     * @param name The name of the package
     * @param directory The directory of the package
     * @param base The path of the package to the run time, with a slash at its end
     */
    CommonJsModules(String name, Path directory, String base) {
        this.packageName = name;
        // what is below the directory is told by its normalized path
        this.directory = directory.normalize();
        this.base = base;
    }

    String base() {
        return base;
    }

    /**
     * @param file A file of the package
     * @return The path of its module to the run time
     */
    String modulePath(Path file) {
        String path = base + directory.relativize(file).toString().replace('\\', '/');
        return path.endsWith(".js") ? path : path + ".js";
    }

    /**
     * @param file A file of the package that is imported by a name
     * @return The path of the module that name stands for
     */
    String entryPath(Path file) {
        return modulePath(file) + FACADE;
    }

    /**
     * @param target What an entry of the package names
     * @return The file it stands for, or null if there is none
     */
    @Nullable Path resolve(String target) {
        return resolve(directory.resolve(target));
    }

    /**
     * @param entries Files of the package
     * @param packages The modules by the names a package can be imported by. To require any other name fails when it
     *     is done.
     * @param scope The paths of the packages that are given by a name in place of those
     * @param installed The copies of the packages installed for the files, by the names of the packages: what such a
     *     copy does not export is not required from another copy, and requiring it fails as it does on Node.js
     * @param open The copies of the packages installed for the files that say nothing of what they export, by the names
     *     of the packages: a file of such a copy is required from it, and not from another copy
     * @param inCopy The path of the module that a name stands for in the open copy of its package, or null where the
     *     copy has no such file, and requiring it fails
     * @param required The path of the module that a file is given for a name where that is another than a module that
     *     imports the name is given, or where the packages have none for the name; null for any other name
     * @param warnings Receives what the build is to be told of a file: that it requires a module of Node.js the run
     *     time does not have, one there is no module for, or an ECMAScript module where it may never come to
     * @return The modules of the files and of every file they require, by their paths to the run time
     * @throws IOException If a file cannot be read
     */
    Map<String, String> convert(Iterable<Path> entries, Map<String, String> packages, Map<String, String> scope, Map<String, String> installed,
                                Map<String, String> open, Function<String, @Nullable String> inCopy, Function<String, @Nullable String> required,
                                List<String> warnings) throws IOException {
        Map<String, String> modules = new LinkedHashMap<>();
        Deque<Path> pending = new ArrayDeque<>();
        for (Path entry : entries) {
            pending.add(entry);
            modules.put(entryPath(entry), facade(entry));
        }
        while (!pending.isEmpty()) {
            Path file = pending.removeFirst();
            if (modules.containsKey(modulePath(file))) {
                continue;
            }
            modules.put(modulePath(file), file.toString().endsWith(JSON_ENDING) ? json(file) : module(file, packages, scope, installed, open, inCopy, required, pending, warnings));
        }
        return modules;
    }

    private static String json(Path file) throws IOException {
        return "var value;\nvar read;\nexport function __require() {\n    if (!read) {\n        value = JSON.parse(" + literal(new String(Files.readAllBytes(file), StandardCharsets.UTF_8))
            + ");\n        read = true;\n    }\n    return value;\n}\n";
    }

    private String module(Path file, Map<String, String> packages, Map<String, String> scope, Map<String, String> installed, Map<String, String> open,
                          Function<String, @Nullable String> inCopy, Function<String, @Nullable String> given, Deque<Path> pending, List<String> warnings) throws IOException {
        StringBuilder imports = new StringBuilder();
        StringBuilder cases = new StringBuilder();
        String path = modulePath(file);
        JavaScriptCode code = code(file);
        // what the file requires, and of what its code requires whether every call is one the file may never make. A
        // call that a string or a regular expression holds is taken for one as well, since to import what is not
        // needed is the lesser error where the source was read wrongly. The build is told nothing of such a call.
        Set<String> required = new LinkedHashSet<>();
        Map<String, Boolean> calls = new HashMap<>();
        Matcher call = REQUIRE.matcher(code.text());
        while (call.find()) {
            String name = call.group(1) != null ? call.group(1) : call.group(2);
            required.add(name);
            if (!code.isQuoted(call.start())) {
                calls.merge(name, code.isGuarded(call.start()), Boolean::logicalAnd);
            }
        }
        List<String> hoisted = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        List<String> absentGuarded = new ArrayList<>();
        List<String> unexported = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<String> nowhere = new ArrayList<>();
        List<String> nowhereGuarded = new ArrayList<>();
        int count = 0;
        for (String name : required) {
            Boolean guarded = calls.get(name);
            String imported = "__required" + ++count;
            if (name.startsWith(".")) {
                Path other = resolve(file.resolveSibling(name));
                if (other != null) {
                    pending.add(other);
                    imports.append("import { __require as ").append(imported).append(" } from ").append(literal(modulePath(other))).append(";\n");
                    cases.append(JS_CASE).append(literal(name)).append(JS_RETURN).append(imported).append("();\n");
                } else if (guarded != null) {
                    (guarded ? nowhereGuarded : nowhere).add(name);
                }
                continue;
            }
            String own = given.apply(name);
            if (own == null && !scope.containsKey(name) && installed.containsKey(NpmPackages.packageNamed(name))) {
                // the copy of the package installed for the file does not export it: to require it fails, and another
                // copy is not asked
                if (guarded != null) {
                    unexported.add(name);
                }
                continue;
            }
            String target = own != null ? own : scope.containsKey(name) ? scope.get(name) : packages.get(name);
            boolean byPath = own != null || scope.containsKey(name);
            if (!byPath && open.containsKey(NpmPackages.packageNamed(name))) {
                // the copy of the package installed for the file says nothing of what it exports: the file is required
                // from that copy, as on Node.js, and where the copy has no such file, not from another copy
                target = inCopy.apply(name);
                if (target == null) {
                    if (guarded != null) {
                        missing.add(name);
                    }
                    continue;
                }
                byPath = true;
            }
            String node = NodeTypings.module(name);
            if (target == null && node != null) {
                // a module of Node.js the run time has, where no package of the name is installed: what it exports by default
                // is what Node.js gives a file that requires it
                imports.append("import ").append(imported).append(" from ").append(literal(node)).append(";\n");
                cases.append(JS_CASE).append(literal(name)).append(JS_RETURN).append(imported).append(";\n");
            } else if (target != null && target.endsWith(FACADE)) {
                // a package in this format too, which runs when it is required
                imports.append("import { __require as ").append(imported).append(" } from ").append(literal(target.substring(0, target.length() - FACADE.length()))).append(";\n");
                cases.append(JS_CASE).append(literal(name)).append(JS_RETURN).append(imported).append("();\n");
            } else if (target != null) {
                // an ECMAScript module, which nothing loads at the place of a call: it is imported with this module,
                // also where the file would not have required it, and what it throws as it loads is not thrown by the call
                imports.append("import * as ").append(imported).append(" from ").append(literal(byPath ? target : name)).append(";\n");
                cases.append(JS_CASE).append(literal(name)).append(JS_RETURN).append(imported).append(";\n");
                if (Boolean.TRUE.equals(guarded)) {
                    hoisted.add(name);
                }
            } else if (guarded != null && NodeBuiltIns.isAbsent(name)) {
                (guarded ? absentGuarded : absent).add(name);
            } else if (guarded != null) {
                (guarded ? nowhereGuarded : nowhere).add(name);
            }
        }
        String subject = packageName + ": " + path + " requires ";
        if (!absent.isEmpty()) {
            warnings.add(subject + "modules of Node.js the run time does not have (" + String.join(", ", absent) + "): the file fails when it runs");
        }
        if (!unexported.isEmpty()) {
            warnings.add(subject + String.join(", ", unexported) + ", which the copy installed for it does not export: such a call fails if the file makes it");
        }
        if (!missing.isEmpty()) {
            warnings.add(subject + String.join(", ", missing) + ", which the copy installed for it does not have: such a call fails if the file makes it");
        }
        if (!nowhere.isEmpty()) {
            warnings.add(subject + String.join(", ", nowhere) + NpmPackages.NOWHERE + "the file fails when it runs");
        }
        if (!nowhereGuarded.isEmpty()) {
            warnings.add(subject + "in a block or after a condition " + String.join(", ", nowhereGuarded) + NpmPackages.NOWHERE + "such a call fails if the file makes it");
        }
        if (!absentGuarded.isEmpty()) {
            warnings.add(subject + "modules of Node.js the run time does not have in a block or after a condition (" + String.join(", ", absentGuarded)
                + "): such a call fails if the file makes it");
        }
        if (!hoisted.isEmpty()) {
            warnings.add(subject + "ECMAScript modules in a block or after a condition (" + String.join(", ", hoisted) + "): they are imported when the file is loaded, "
                + "whether or not the file comes to require them, and an error of one is not caught by the file");
        }
        return imports + """
            // a variable and functions, which are there before the module runs: files that require each other need them
            var __module;
            // the process of the run time, with the NODE_ENV of a deployed package where the environment sets none
            function __process() {
                const process = globalThis.process;
                return process?.env?.NODE_ENV !== undefined ? process : { ...process, env: { ...process?.env, NODE_ENV: "production" } };
            }
            function __load(name) {
                switch (name) {
            """
            + cases
            + "        default: throw Object.assign(new Error(\"Cannot find module '\" + name + \"', required by " + path
            + ": it is no package the build was given, and of the modules of Node.js only " + String.join(", ", new TreeSet<>(NodeTypings.MODULES))
            + " are there\"), "
            + "{ code: \"MODULE_NOT_FOUND\" });\n    }\n}\n"
            + "export function __require() {\n    if (__module === undefined) {\n        __module = { exports: {}, id: " + literal(path) + ", filename: " + literal(path)
            + ", loaded: false };\n        try {\n            new Function(\"exports\", \"module\", \"require\", \"__filename\", \"__dirname\", \"global\", \"process\", "
            + literal(source(file) + "\n//# sourceURL=" + path) + ")\n                .call(__module.exports, __module.exports, __module, __load, " + literal(path) + ", "
            + literal(path.substring(0, path.lastIndexOf('/'))) + ", globalThis, __process());\n"
            // a file that throws as it runs is run again by the next that requires it, as Node.js forgets it
            + "        } catch (error) {\n            __module = undefined;\n            throw error;\n        }\n"
            + "        __module.loaded = true;\n    }\n    return __module.exports;\n}\n";
    }

    // What an ECMAScript module imports: the file is run, and what it exports has the names its source says
    private String facade(Path file) throws IOException {
        StringBuilder module = new StringBuilder("import { __require } from ").append(literal(modulePath(file))).append(";\nconst __exports = __require();\nexport default __exports;\n");
        List<String> names = new ArrayList<>(names(file, new LinkedHashSet<>()));
        for (int i = 0; i < names.size(); i++) {
            module.append("const __export").append(i).append(" = __exports?.").append(names.get(i)).append(";\n");
        }
        if (!names.isEmpty()) {
            module.append("export {");
            for (int i = 0; i < names.size(); i++) {
                module.append(i == 0 ? " " : ", ").append("__export").append(i).append(" as ").append(names.get(i));
            }
            module.append(" };\n");
        }
        return module.toString();
    }

    // The names a file exports, as far as its source says, with those of the files it hands on
    private Set<String> names(Path file, Set<Path> visited) throws IOException {
        Set<String> names = new TreeSet<>();
        if (!visited.add(file) || file.toString().endsWith(JSON_ENDING)) {
            return names;
        }
        String code = code(file).text();
        for (Pattern pattern : List.of(EXPORTED, DEFINED)) {
            Matcher exported = pattern.matcher(code);
            while (exported.find()) {
                names.add(exported.group(1));
            }
        }
        JavaScriptCode read = code(file);
        Matcher object = LITERAL.matcher(code);
        while (object.find()) {
            if (read.isQuoted(object.start())) {
                continue;
            }
            for (String member : members(code, object.end(), read)) {
                Matcher name = LITERAL_NAME.matcher(member);
                if (name.find()) {
                    names.add(name.group(1));
                }
            }
        }
        Matcher handedOn = HANDED_ON.matcher(code);
        while (handedOn.find()) {
            Path other = handedOn.group(1).startsWith(".") ? resolve(file.resolveSibling(handedOn.group(1))) : null;
            if (other != null) {
                names.addAll(names(other, visited));
            }
        }
        names.removeAll(NOT_EXPORTED);
        return names;
    }

    // The members of the object that starts before a place of the code, each as it is written: at the commas that are
    // in the object itself and not in what a member is given
    static List<String> members(String code, int from, JavaScriptCode read) {
        List<String> members = new ArrayList<>();
        int depth = 0;
        int start = from;
        for (int i = from; i < code.length(); i++) {
            if (read.isQuoted(i)) {
                continue;
            }
            char c = code.charAt(i);
            if (c == '{' || c == '(' || c == '[') {
                depth++;
            } else if ((c == '}' || c == ')' || c == ']') && depth > 0) {
                depth--;
            } else if (c == '}' || c == ',' && depth == 0) {
                members.add(code.substring(start, i));
                start = i + 1;
                if (c == '}') {
                    return members;
                }
            }
        }
        // an object that is not closed says nothing
        return List.of();
    }

    // The file a path names as Node.js finds it: the file, or one of the name with an ending, or else a directory of
    // the name by what the main of its package.json names, and then by its index
    private @Nullable Path resolve(Path named) {
        Path file = resolve(named, FILE_ENDINGS);
        return file != null ? file : resolveDirectory(named);
    }

    /**
     * @param target A directory of the package, which a name with a slash at its end names
     * @return The file it stands for as Node.js finds it, by the main of its package.json and then by its index, or
     *     null if there is none
     */
    @Nullable Path resolveDirectory(String target) {
        return resolveDirectory(directory.resolve(target));
    }

    private @Nullable Path resolveDirectory(Path named) {
        Path manifest = named.normalize().resolve("package.json");
        String main = manifest.startsWith(directory) && Files.isRegularFile(manifest) ? NpmPackages.mainOf(manifest) : null;
        if (main != null) {
            Path file = resolve(named.resolve(main), FILE_ENDINGS);
            if (file == null) {
                file = resolve(named.resolve(main), INDEX_ENDINGS);
            }
            if (file != null) {
                return file;
            }
        }
        return resolve(named, INDEX_ENDINGS);
    }

    private @Nullable Path resolve(Path named, List<String> endings) {
        for (String ending : endings) {
            Path file = Path.of(named.normalize() + ending);
            if (file.startsWith(directory) && Files.isRegularFile(file) && !file.toString().endsWith(NATIVE_ENDING)) {
                return file;
            }
        }
        return null;
    }

    private String source(Path file) throws IOException {
        String source = sources.get(file);
        if (source == null) {
            // a file of a package may hold anything, and one that nothing loads is no reason to fail
            source = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            // a line for a shell to run the file with
            source = source.startsWith("#!") ? "//" + source : source;
            sources.put(file, source);
        }
        return source;
    }

    // The source as it is read to tell its code from its comments, in which names are looked for
    private JavaScriptCode code(Path file) throws IOException {
        JavaScriptCode code = codes.get(file);
        if (code == null) {
            code = JavaScriptCode.read(source(file));
            codes.put(file, code);
        }
        return code;
    }

    // A text as a literal of JavaScript
    static String literal(String text) {
        StringBuilder literal = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> literal.append("\\\"");
                case '\\' -> literal.append("\\\\");
                case '\n' -> literal.append("\\n");
                case '\r' -> literal.append("\\r");
                default -> {
                    if (c < ' ' || c == '\u2028' || c == '\u2029' || Character.isSurrogate(c)) {
                        literal.append(String.format("\\u%04x", (int) c));
                    } else {
                        literal.append(c);
                    }
                }
            }
        }
        return literal.append('"').toString();
    }
}
