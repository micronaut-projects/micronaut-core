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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads npm packages from a {@code node_modules} directory into what the run time loads: the JavaScript modules of
 * each package, and for every name a package can be imported by the module that answers it.
 *
 * <p>The run time resolves nothing itself. Which file {@code import … from "chai"} or
 * {@code "@vitest/utils/error"} means is decided here, from the {@code exports} of the package or, where it has
 * none, from its {@code module} or {@code main}. Modules in the ECMAScript format are taken as they are. A package that
 * has none is taken in the CommonJS format, its files written as modules, see {@link CommonJsModules}.</p>
 *
 * <p>A package installed below another, which is how npm installs a version of a package that differs from the one
 * at the top, is imported by its path: the loader of the run time is told the name of a package, and not which
 * module imports it, so the path is written into the modules of the package that is given it. A pattern of the {@code exports} of a package stands for every file it
 * matches, and an export that is {@code null} hides what it matches.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class NpmPackages {

    /**
     * Where the run time looks for the names packages are imported by: a line for each, the name and the path of
     * its module.
     */
    public static final String IMPORTS_FILE = "META-INF/micronaut/typescript/package.imports";

    private static final String MODULE = "module";
    private static final String JSON_ENDING = ".json";
    private static final String MANIFEST = "package.json";
    private static final String EXPORTS = "exports";
    private static final String TYPES_SCOPE = "@types/";
    // a warning of a file that needs modules of Node.js: the package, the file, and the modules, which are named last
    private static final Pattern NODE_NEED = Pattern.compile(
        "^([^:]+): (\\S+) (?:imports|requires) modules of Node\\.js the run time does not have.*\\(([^()]+)\\): ");
    private static final Pattern COMMON_JS_FILE = Pattern.compile(".*\\.(?:js|cjs|json)");
    // a name something is imported by: from "name", import "name" and import("name")
    private static final Pattern IMPORTED = Pattern.compile("(\\bfrom\\s*|\\bimport\\s*\\(?\\s*)([\"'])([^\"'\\n]+)\\2");
    private static final String MODULES = "META-INF/micronaut/typescript/modules";
    // a part of the path of a file that names a file as it is on every file system: letters, digits and a few marks,
    // not ending in a dot, and none of the names Windows keeps for devices
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z0-9_@+~-][A-Za-z0-9._@+~-]*(?<!\\.)");
    private static final Pattern DEVICE_NAME = Pattern.compile("(?i)(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?");
    private static final String ROOT = "/node_modules/";
    private static final String NODE_MODULES = "node_modules";
    // where the modules are that stand for what the copy of a package installed for a module does not export, each
    // throwing as it loads: no package has a name that starts with a dot, so no module of one is there
    private static final String NOT_EXPORTED = ROOT + ".micronaut/not-exported";
    // The conditions of an export that select a module to import, in the order they are tried
    private static final List<String> CONDITIONS = List.of("import", MODULE, "default");
    private static final List<String> COMMON_JS_CONDITIONS = List.of("require", "default");
    // what Node.js tries after the main file a package names where there is no such file
    private static final List<String> MAIN_ENDINGS = List.of(".js", ".mjs", "/index.js", "/index.mjs");

    private final Map<String, Path> files = new LinkedHashMap<>();
    private final Map<String, String> converted = new LinkedHashMap<>();
    private final Map<CommonJsModules, Collection<Path>> commonJs = new LinkedHashMap<>();
    private final Map<String, String> importPaths = new LinkedHashMap<>();
    // the packages installed below others, by the path of what they are installed below
    private final Map<String, Map<String, String>> scopes = new LinkedHashMap<>();
    // the copies of the packages installed below others, each by the name of its package, by the path of what they
    // are installed below: a copy is there whatever it exports
    private final Map<String, Map<String, String>> copies = new LinkedHashMap<>();
    // those of the copies whose package.json says what they export: what such a copy does not export is not imported
    // from it. One that says nothing exports every file, as Node.js has it
    private final Set<String> sealed = new HashSet<>();
    // the names of the packages by their paths to the run time
    private final Map<String, String> packageNames = new LinkedHashMap<>();
    // the ECMAScript modules of packages whose entries are in the CommonJS format, by the paths of the packages: they
    // are copied once a file in that format requires one of them, with the modules they import
    private final Map<String, Map<String, Path>> uncopied = new HashMap<>();
    // the directories of the packages by their paths to the run time
    private final Map<String, Path> directories = new HashMap<>();
    private final List<String> leftOut = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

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
                if (!seen.add(name) || name.startsWith(TYPES_SCOPE)) {
                    continue;
                }
                Path directory = nodeModules.resolve(name).normalize();
                JsonNode description = manifest(directory);
                if (description == null) {
                    read.leftOut.add(name + ": not installed in " + nodeModules);
                    continue;
                }
                String base = ROOT + name + "/";
                read.add(name, directory, description, base, read.importPaths);
                List<String> needed = dependencies(description);
                Map<String, String> scope = read.nested(directory, base, Map.of(), Map.of(), needed);
                if (!scope.isEmpty()) {
                    read.scopes.put(base, scope);
                }
                pending.addAll(needed);
            }
            // a package that one asked for has installed below it, and that has no copy at the top, is imported by its
            // name at the top as well: npm may leave it below the package that needs it where it could have put it at
            // the top, and a module that works with the package asked for, as Micronaut's do with Vitest, imports it.
            // All of what it exports is imported from one copy, that below the first package asked for that has one:
            // two copies below two packages may be two versions, whose modules do not go together
            Map<String, String> promotedFrom = new LinkedHashMap<>();
            for (String name : packages) {
                Map<String, String> below = read.scopes.getOrDefault(ROOT + name + "/", Map.of());
                Map<String, Map<String, String>> byPackage = new LinkedHashMap<>();
                below.forEach((specifier, path) -> byPackage.computeIfAbsent(packageNamed(specifier), k -> new LinkedHashMap<>()).put(specifier, path));
                byPackage.forEach((pkg, specifiers) -> {
                    if (Files.isDirectory(nodeModules.resolve(pkg))) {
                        return;
                    }
                    String owner = promotedFrom.putIfAbsent(pkg, name);
                    if (owner == null) {
                        read.importPaths.putAll(specifiers);
                    } else if (!owner.equals(name) && !Objects.equals(read.copies(ROOT + owner + "/").get(pkg), read.copies(ROOT + name + "/").get(pkg))) {
                        read.warnings.add(pkg + " is installed below both " + owner + " and " + name + " and at the top under neither: "
                            + "it is imported by its name from the copy below " + owner);
                    }
                });
            }
            // once every package is known, since a file may require one. A file that is required from a copy that
            // says nothing of what it exports is converted with that copy's files, and so after the file that requires it
            Map<CommonJsModules, Set<Path>> toConvert = new LinkedHashMap<>();
            read.commonJs.forEach((modules, entries) -> toConvert.put(modules, new LinkedHashSet<>(entries)));
            Map<CommonJsModules, Set<Path>> done = new HashMap<>();
            boolean more = true;
            while (more) {
                more = false;
                for (Map.Entry<CommonJsModules, Set<Path>> entries : List.copyOf(toConvert.entrySet())) {
                    CommonJsModules modules = entries.getKey();
                    Set<Path> converted = done.get(modules);
                    List<Path> fresh = entries.getValue().stream().filter(file -> converted == null || !converted.contains(file)).toList();
                    if (converted != null && fresh.isEmpty()) {
                        continue;
                    }
                    Map<String, String> installed = read.copies(modules.base());
                    Map<String, String> open = read.open(installed);
                    List<String> found = new ArrayList<>();
                    read.converted.putAll(modules.convert(fresh, read.importPaths, read.scope(modules.base()), read.sealed(installed), open,
                        specifier -> read.inOpenCopy(specifier, open.get(packageNamed(specifier)), toConvert), found));
                    // a file converted again, as one more file of its package asks for it, is told of once
                    found.stream().filter(warning -> !read.warnings.contains(warning)).forEach(read.warnings::add);
                    done.computeIfAbsent(modules, k -> new HashSet<>()).addAll(fresh);
                    more = true;
                }
            }
            for (Map.Entry<String, Path> file : List.copyOf(read.files.entrySet())) {
                Map<String, String> scope = read.scope(file.getKey());
                Map<String, String> installed = read.copies(file.getKey());
                boolean rewritten = !scope.isEmpty() || !installed.isEmpty();
                // a module that is copied as it is is read for what it imports alone, whatever its bytes are
                String source = rewritten ? Files.readString(file.getValue()) : new String(Files.readAllBytes(file.getValue()), StandardCharsets.UTF_8);
                read.warnOfNodeModules(file.getKey(), source, scope);
                if (rewritten) {
                    Map<String, String> sealedCopies = read.sealed(installed);
                    read.warnOfUnexported(file.getKey(), source, scope, sealedCopies);
                    for (String specifier : unexportedImports(JavaScriptCode.read(source), scope, sealedCopies).keySet()) {
                        String standIn = unexported(specifier, sealedCopies);
                        if (standIn != null) {
                            read.converted.putIfAbsent(standIn, notExported(specifier, sealedCopies));
                        }
                    }
                    read.files.remove(file.getKey());
                    read.converted.put(file.getKey(), withPaths(source, scope, installed, sealedCopies));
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
     * @return The modules whose text is not that of their file, by the path the run time loads them from: those written
     *     for files in the CommonJS format, and those that import a package installed below another
     */
    public Map<String, String> converted() {
        return converted;
    }

    /**
     * @return The path of the module that answers each name a package can be imported by
     */
    public Map<String, String> imports() {
        return importPaths;
    }

    /**
     * @return What was not taken, each with the reason
     */
    public List<String> leftOut() {
        return leftOut;
    }

    /**
     * Gives what the build is to be told of the packages, each with the package and the file it is about: that a file
     * imports or requires a module of Node.js the run time does not have, which fails when the file does so, and that
     * a file in the CommonJS format requires an ECMAScript module where it may never come to, which is imported
     * all the same.
     *
     * @return The warnings
     */
    public List<String> warnings() {
        return warnings;
    }

    /**
     * Gives the packages that need a module of Node.js the run time does not have, one line for each package: the
     * modules it needs, in how many of its files, and what Micronaut has in the place of each. It is what
     * {@link #warnings()} says of the files of a package, brought together for whoever installed the package and can
     * change none of its files.
     *
     * @return A line for each such package, in the order the packages were read in
     */
    public List<String> needs() {
        // by package: its files that need a module, and the modules
        Map<String, Map.Entry<Set<String>, Set<String>>> needed = new LinkedHashMap<>();
        for (String warning : warnings) {
            Matcher need = NODE_NEED.matcher(warning);
            if (need.find()) {
                Map.Entry<Set<String>, Set<String>> of = needed.computeIfAbsent(need.group(1), name -> Map.entry(new LinkedHashSet<>(), new TreeSet<>()));
                of.getKey().add(need.group(2));
                for (String specifier : need.group(3).split(", ", -1)) {
                    of.getValue().add(NodeBuiltIns.module(specifier));
                }
            }
        }
        List<String> needs = new ArrayList<>();
        needed.forEach((name, of) -> {
            Set<String> named = of.getValue();
            int count = of.getKey().size();
            StringBuilder line = new StringBuilder(name).append(": needs modules of Node.js the run time does not have (").append(String.join(", ", named))
                .append(") in ").append(count).append(count == 1 ? " file" : " files").append(". What of the package uses them fails. In their place Micronaut has");
            String separator = " ";
            for (String module : named) {
                line.append(separator).append("for ").append(module).append(": ").append(NodeBuiltIns.insteadOf(module));
                separator = "; ";
            }
            needs.add(line.toString());
        });
        return needs;
    }

    /**
     * Writes the modules and the names they are imported by where the run time finds them on a class path.
     *
     * @param output A directory of the class path
     * @throws IOException If a file cannot be written
     */
    public void writeTo(Path output) throws IOException {
        for (Map.Entry<String, Path> file : files.entrySet()) {
            Path target = moduleFile(output, file.getKey());
            Files.createDirectories(target.getParent());
            Files.copy(file.getValue(), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        for (Map.Entry<String, String> module : converted.entrySet()) {
            Path target = moduleFile(output, module.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target, module.getValue());
        }
        StringBuilder lines = new StringBuilder();
        importPaths.forEach((name, path) -> lines.append(name).append(' ').append(path).append('\n'));
        Path target = output.resolve(IMPORTS_FILE);
        Files.createDirectories(target.getParent());
        Files.writeString(target, lines);
    }

    // The file a module is written to: below the directory of the modules, and nowhere else, whatever its path says
    private static Path moduleFile(Path output, String path) throws IOException {
        Path modules = output.resolve(MODULES).normalize();
        Path target = output.resolve(MODULES + path).normalize();
        if (!target.startsWith(modules) || target.equals(modules)) {
            throw new IOException("The path of a module leads out of " + modules + ": " + path);
        }
        return target;
    }

    /**
     * Writes packages to a directory of a class path. The arguments are the {@code node_modules} directory, the
     * directory to write to, and the names of the packages. A named package that is not installed fails the run,
     * with status 1: an application that is built without it does not start. A package one of them depends on
     * and that is not installed is said and left out, since a package may name what it can do without.
     *
     * @param args The arguments
     * @throws IOException If a file cannot be written
     */
    static void main(String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("Expected: <node_modules> <output> <package>...");
            System.exit(2);
        }
        NpmPackages packages = read(Path.of(args[0]), List.of(args).subList(2, args.length));
        packages.writeTo(Path.of(args[1]));
        packages.leftOut().forEach(reason -> System.err.println("Left out " + reason));
        packages.warnings().forEach(warning -> System.err.println("warning: " + warning));
        packages.needs().forEach(need -> System.err.println("needs: " + need));
        List<String> missing = notInstalled(Path.of(args[0]), List.of(args).subList(2, args.length));
        if (!missing.isEmpty()) {
            System.err.println("error: not installed in " + args[0] + ": " + String.join(", ", missing) + ". Install the packages of the project first.");
            System.exit(1);
        }
    }

    /**
     * @param nodeModules The {@code node_modules} directory
     * @param names The names of packages
     * @return Those of them that have nothing to load because they are not installed
     */
    static List<String> notInstalled(Path nodeModules, List<String> names) {
        List<String> missing = new ArrayList<>();
        for (String name : names) {
            // declarations are for the compiler: they are not looked for, and so not missed
            if (!name.startsWith(TYPES_SCOPE) && !Files.isRegularFile(nodeModules.resolve(name).resolve(MANIFEST))) {
                missing.add(name);
            }
        }
        return missing;
    }

    // Takes the packages installed below another one, each a version that package needs and that differs from the one
    // at the top. They are imported by their paths, which are written into the modules that import them: the run time
    // is told the name of a package, and not which module imports it.
    private Map<String, String> nested(Path directory, String base, Map<String, String> outer, Map<String, String> outerCopies, List<String> needed) throws IOException {
        Path below = directory.resolve(NODE_MODULES);
        if (!Files.isDirectory(below)) {
            return outer;
        }
        Map<String, String> scope = new LinkedHashMap<>(outer);
        Map<String, String> installedHere = new LinkedHashMap<>(outerCopies);
        Map<String, JsonNode> descriptions = new LinkedHashMap<>();
        for (String nested : installed(below)) {
            JsonNode description = manifest(below.resolve(nested));
            if (description == null || nested.startsWith(TYPES_SCOPE)) {
                continue;
            }
            // the copy installed here is the package for what is below this directory: what a copy further out
            // exports and this one does not is not exported to them
            scope.keySet().removeIf(specifier -> packageNamed(specifier).equals(nested));
            installedHere.put(nested, base + NODE_MODULES + "/" + nested);
            JsonNode exports = description.get(EXPORTS);
            if (exports != null && !exports.isNull()) {
                sealed.add(base + NODE_MODULES + "/" + nested);
            }
            add(nested, below.resolve(nested), description, base + NODE_MODULES + "/" + nested + "/", scope);
            descriptions.put(nested, description);
        }
        copies.put(base, installedHere);
        // once every package installed here is known: each is given the others, and so is what is installed below it
        for (Map.Entry<String, JsonNode> nested : descriptions.entrySet()) {
            String nestedBase = base + NODE_MODULES + "/" + nested.getKey() + "/";
            List<String> neededBelow = dependencies(nested.getValue());
            scopes.put(nestedBase, nested(below.resolve(nested.getKey()), nestedBase, scope, installedHere, neededBelow));
            needed.addAll(neededBelow);
        }
        // what is installed here is not needed at the top
        needed.removeIf(installedHere::containsKey);
        return scope;
    }

    // The packages the modules below a path are given other than those at the top
    private Map<String, String> scope(String path) {
        Map<String, String> found = Map.of();
        int length = 0;
        for (Map.Entry<String, Map<String, String>> scope : scopes.entrySet()) {
            if (path.startsWith(scope.getKey()) && scope.getKey().length() > length) {
                found = scope.getValue();
                length = scope.getKey().length();
            }
        }
        return found;
    }

    // The copies of packages installed for the modules below a path, each by the name of its package
    private Map<String, String> copies(String path) {
        Map<String, String> found = Map.of();
        int length = 0;
        for (Map.Entry<String, Map<String, String>> installed : copies.entrySet()) {
            if (path.startsWith(installed.getKey()) && installed.getKey().length() > length) {
                found = installed.getValue();
                length = installed.getKey().length();
            }
        }
        return found;
    }

    // Tells the build of the modules that a module imports from a copy of a package installed for it, and that the copy
    // does not export: Node.js refuses them, and so does the run time
    private void warnOfUnexported(String path, String source, Map<String, String> scope, Map<String, String> installed) {
        List<String> loaded = new ArrayList<>();
        List<String> asked = new ArrayList<>();
        unexportedImports(JavaScriptCode.read(source), scope, installed).forEach((name, dynamic) -> (dynamic ? asked : loaded).add(name));
        String subject = packageOf(path) + ": " + path + " imports ";
        if (!loaded.isEmpty()) {
            warnings.add(subject + String.join(", ", loaded) + ", which the copy installed for it does not export: the module fails when it is loaded");
        }
        if (!asked.isEmpty()) {
            warnings.add(subject + "with import() " + String.join(", ", asked) + ", which the copy installed for it does not export: such an import fails if the module makes it");
        }
    }

    // Tells the build of the modules of Node.js that a module of a package imports and the run time does not have. A
    // bare name means a package where one of the name is installed.
    private void warnOfNodeModules(String path, String source, Map<String, String> scope) {
        if (absentNodeModules(source, null, scope).isEmpty()) {
            return;
        }
        // what a comment or a string says is nothing the module imports
        JavaScriptCode code = JavaScriptCode.read(source);
        List<String> loaded = new ArrayList<>();
        List<String> asked = new ArrayList<>();
        absentNodeModules(code.text(), code, scope).forEach((name, dynamic) -> (dynamic ? asked : loaded).add(name));
        String subject = packageOf(path) + ": " + path + " imports modules of Node.js the run time does not have ";
        if (!loaded.isEmpty()) {
            warnings.add(subject + "(" + String.join(", ", loaded) + "): the module fails when it is loaded");
        }
        if (!asked.isEmpty()) {
            warnings.add(subject + "with import() (" + String.join(", ", asked) + "): such an import fails if the module makes it");
        }
    }

    // The modules of Node.js the run time does not have that a text imports, each with whether it does so with import() alone
    private Map<String, Boolean> absentNodeModules(String text, @Nullable JavaScriptCode code, Map<String, String> scope) {
        Map<String, Boolean> absent = new LinkedHashMap<>();
        Matcher imported = IMPORTED.matcher(text);
        while (imported.find()) {
            String name = imported.group(3);
            if (!scope.containsKey(name) && !importPaths.containsKey(name) && NodeBuiltIns.isAbsent(name) && (code == null || !code.isQuoted(imported.start()))) {
                absent.merge(name, imported.group(1).indexOf('(') >= 0, Boolean::logicalAnd);
            }
        }
        return absent;
    }

    // The name of the package a module is of
    private String packageOf(String path) {
        String found = "";
        int length = 0;
        for (Map.Entry<String, String> named : packageNames.entrySet()) {
            if (path.startsWith(named.getKey()) && named.getKey().length() > length) {
                found = named.getValue();
                length = named.getKey().length();
            }
        }
        return found;
    }

    // Writes the paths of the packages installed below another into what a module imports. What a comment or a
    // string says is nothing the module imports, and stays as it is.
    static String withPaths(String source, Map<String, String> scope) {
        return withPaths(source, scope, Map.of(), Map.of());
    }

    // As above, and a module of a package whose copy is installed for the module and not in the scope is imported from
    // that copy: by its path in it where the copy says nothing of what it exports, and otherwise from a module that
    // throws, since the copy does not export it
    static String withPaths(String source, Map<String, String> scope, Map<String, String> installed, Map<String, String> sealedCopies) {
        JavaScriptCode code = JavaScriptCode.read(source);
        Matcher found = IMPORTED.matcher(code.text());
        StringBuilder written = new StringBuilder(source.length());
        int copied = 0;
        while (found.find()) {
            String specifier = found.group(3);
            String path = scope.containsKey(specifier) ? scope.get(specifier)
                : sealedCopies.containsKey(packageNamed(specifier)) ? unexported(specifier, sealedCopies) : inCopy(specifier, installed);
            if (path != null && !code.isQuoted(found.start())) {
                written.append(source, copied, found.start(3)).append(path);
                copied = found.end(3);
            }
        }
        return written.append(source, copied, source.length()).toString();
    }

    // Where a module imports a module of a package whose copy is installed for it, and that copy does not export it:
    // the path of a module that throws as it loads, so that the import fails as it does on Node.js, and does not load
    // the module of another copy of the package, nor a file of the copy that it does not export. Null where no copy is
    // installed for the module, and it is imported by its name.
    static @Nullable String unexported(String specifier, Map<String, String> installed) {
        String pkg = packageNamed(specifier);
        String copy = installed.get(pkg);
        if (copy == null) {
            return null;
        }
        // the path is that of a file the build writes: a subpath that is not names of files as they are, as one with
        // .. in it, is named by its digest, and leads nowhere else
        String subpath = specifier.substring(pkg.length());
        return NOT_EXPORTED + copy + (isPlain(subpath) ? subpath : "/.digest-" + digest(subpath)) + ".js";
    }

    // Whether the subpath of a specifier is nothing, or names of files as they are each after a slash: none of them
    // empty, . or .., nor with what a file system reads otherwise
    static boolean isPlain(String subpath) {
        if (subpath.isEmpty()) {
            return true;
        }
        if (!subpath.startsWith("/")) {
            return false;
        }
        for (String name : subpath.substring(1).split("/", -1)) {
            if (!PLAIN_NAME.matcher(name).matches() || DEVICE_NAME.matcher(name).matches()) {
                return false;
            }
        }
        return true;
    }

    private static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the platform", e);
        }
    }

    // Where a file in the CommonJS format requires by name a file of the copy of a package installed for it, and the
    // copy says nothing of what it exports: the module of that file in that copy, as Node.js loads it, and not one of
    // another copy. A file of the copy in the CommonJS format is converted with the copy's files. Null where the copy
    // has no such file, and to require it fails.
    private @Nullable String inOpenCopy(String specifier, @Nullable String copy, Map<CommonJsModules, Set<Path>> toConvert) {
        String subpath = specifier.substring(packageNamed(specifier).length());
        String base = copy + "/";
        Path directory = directories.get(base);
        if (copy == null || directory == null || subpath.isEmpty() || !staysInside(subpath)) {
            return null;
        }
        CommonJsModules modules = null;
        for (CommonJsModules found : commonJs.keySet()) {
            if (found.base().equals(base)) {
                modules = found;
            }
        }
        boolean registered = modules != null;
        if (modules == null) {
            modules = new CommonJsModules(packageNames.getOrDefault(base, packageNamed(specifier)), directory, base);
        }
        // a subpath that ends with a slash names a directory, as Node.js reads it, and not a file of the name
        Path file = subpath.endsWith("/") ? modules.resolveDirectory(subpath.substring(1)) : modules.resolve(subpath.substring(1));
        if (file == null) {
            return null;
        }
        String fileName = file.getFileName().toString();
        if (isCommonJs(file, directory)) {
            // converted with the copy's files in that format, also where the copy is one of ECMAScript modules
            if (!registered) {
                commonJs.put(modules, new ArrayList<>());
            }
            toConvert.computeIfAbsent(modules, k -> new LinkedHashSet<>()).add(file);
            return modules.entryPath(file);
        }
        if (!fileName.endsWith(".js") && !fileName.endsWith(".mjs")) {
            return null;
        }
        // an ECMAScript module, which the run time loads as it is, and whose imports are written as those of the
        // other modules of the copy
        String path = base + directory.relativize(file).toString().replace('\\', '/');
        // with the other modules of the copy, which it may import
        Map<String, Path> others = uncopied.remove(base);
        if (others != null) {
            others.forEach(files::putIfAbsent);
        }
        files.putIfAbsent(path, file);
        return path;
    }

    // Whether a subpath of a specifier names a file below the package: none of its names empty, . or .., nor with a
    // backslash or a character a path cannot hold. A slash at its end names a directory, and a slash alone the directory
    // of the package.
    private static boolean staysInside(String subpath) {
        if (!subpath.startsWith("/")) {
            return false;
        }
        if (subpath.equals("/")) {
            return true;
        }
        String names = subpath.endsWith("/") ? subpath.substring(1, subpath.length() - 1) : subpath.substring(1);
        for (String name : names.split("/", -1)) {
            if (name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) {
                return false;
            }
        }
        return true;
    }

    // Whether a file of a package is in the CommonJS format, or data, as Node.js reads it: by its ending, and for a .js
    // file, or one with no ending, by the type that the nearest package.json says
    private static boolean isCommonJs(Path file, Path packageDirectory) {
        String name = file.getFileName().toString();
        if (name.endsWith(".cjs") || name.endsWith(JSON_ENDING)) {
            return true;
        }
        if (!name.endsWith(".js") && name.indexOf('.') >= 0) {
            return false;
        }
        for (Path directory = file.getParent(); directory != null && directory.startsWith(packageDirectory); directory = directory.getParent()) {
            Path manifest = directory.resolve(MANIFEST);
            if (Files.isRegularFile(manifest)) {
                try {
                    JsonNode description = manifest(directory);
                    return description == null || !MODULE.equals(text(description.get("type")));
                } catch (IOException | RuntimeException e) {
                    return true;
                }
            }
        }
        return true;
    }

    // The path of a module in the copy of its package installed for the importer, which says nothing of what it exports
    private static @Nullable String inCopy(String specifier, Map<String, String> installed) {
        String pkg = packageNamed(specifier);
        String copy = installed.get(pkg);
        return copy == null ? null : copy + specifier.substring(pkg.length());
    }

    // The copies of those given that say nothing of what they export
    private Map<String, String> open(Map<String, String> installed) {
        Map<String, String> found = new LinkedHashMap<>(installed);
        found.values().removeIf(sealed::contains);
        return found;
    }

    // The copies of those given that say what they export
    private Map<String, String> sealed(Map<String, String> installed) {
        Map<String, String> found = new LinkedHashMap<>();
        installed.forEach((pkg, copy) -> {
            if (sealed.contains(copy)) {
                found.put(pkg, copy);
            }
        });
        return found;
    }

    // The module that stands for what a copy of a package does not export
    private static String notExported(String specifier, Map<String, String> installed) {
        String pkg = packageNamed(specifier);
        String message = specifier + " is not exported by the copy of " + pkg + " at " + installed.get(pkg) + ", which is the copy the importing module is given";
        return "throw new Error(" + CommonJsModules.literal(message) + ");\n";
    }

    // The specifiers a module imports from a copy of a package installed for it that does not export them, each with
    // whether it does so with import() alone
    private static Map<String, Boolean> unexportedImports(JavaScriptCode code, Map<String, String> scope, Map<String, String> installed) {
        Map<String, Boolean> names = new LinkedHashMap<>();
        Matcher found = IMPORTED.matcher(code.text());
        while (found.find()) {
            String specifier = found.group(3);
            if (!scope.containsKey(specifier) && unexported(specifier, installed) != null && !code.isQuoted(found.start())) {
                names.merge(specifier, found.group(1).indexOf('(') >= 0, Boolean::logicalAnd);
            }
        }
        return names;
    }

    // The name of the package a specifier imports from: its first part, or its first two where it names a scope
    static String packageNamed(String specifier) {
        int slash = specifier.indexOf('/');
        if (specifier.startsWith("@") && slash >= 0) {
            slash = specifier.indexOf('/', slash + 1);
        }
        return slash < 0 ? specifier : specifier.substring(0, slash);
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

    /**
     * @param manifest A package.json file
     * @return What its main names, or null where it names nothing, or the file is not there or cannot be read
     */
    static @Nullable String mainOf(Path manifest) {
        Path directory = manifest.getParent();
        if (directory == null) {
            return null;
        }
        try {
            JsonNode description = manifest(directory);
            return description == null ? null : text(description.get("main"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static @Nullable JsonNode manifest(Path directory) throws IOException {
        Path manifest = directory.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest)) {
            return null;
        }
        return Mapper.INSTANCE.readValue(Files.readAllBytes(manifest), Argument.of(JsonNode.class));
    }

    private static List<String> dependencies(JsonNode description) {
        List<String> names = new ArrayList<>();
        JsonNode dependencies = description.get("dependencies");
        if (dependencies != null && dependencies.isObject()) {
            dependencies.entries().forEach(dependency -> names.add(dependency.getKey()));
        }
        return names;
    }

    private void add(String name, Path packageDirectory, JsonNode description, String base, Map<String, String> names) throws IOException {
        // what is below the directory is told by its normalized path: a file of ../ is not
        Path directory = packageDirectory.normalize();
        packageNames.put(base, name);
        directories.put(base, directory);
        boolean module = MODULE.equals(text(description.get("type")));
        // a directory with a package.json of its own says the format of its files, as a package of both formats does
        Map<Path, Optional<Boolean>> types = new HashMap<>();
        List<String> moduleFiles = new ArrayList<>();
        // A package that is a link, as npm installs one from a directory beside the project and pnpm installs every
        // package, is read where the link leads: a walk does not follow the link it starts at.
        Path root = Files.isSymbolicLink(directory) ? directory.toRealPath() : directory;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                Path relative = root.relativize(file);
                if (!relative.startsWith(NODE_MODULES) && isModule(root, file, module, types)) {
                    moduleFiles.add(relative.toString().replace('\\', '/'));
                }
            }
        }
        Map<String, String> entries = new LinkedHashMap<>();
        JsonNode exports = description.get(EXPORTS);
        if (exports != null && exports.isObject() && exports.entries().iterator().hasNext() && exports.entries().iterator().next().getKey().startsWith(".")) {
            List<Map.Entry<String, JsonNode>> patterns = new ArrayList<>();
            List<String> hidden = new ArrayList<>();
            for (Map.Entry<String, JsonNode> export : exports.entries()) {
                if (export.getValue().isNull()) {
                    hidden.add(export.getKey());
                } else if (export.getKey().contains("*")) {
                    patterns.add(export);
                } else {
                    // a name in full is what it names, as Node.js matches it before any pattern, also one that is null
                    String target = target(export.getValue());
                    if (target != null) {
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
                target = text(description.get(MODULE));
            }
            if (target == null) {
                target = text(description.get("main"));
            }
            entries.put(name, target == null ? "index.js" : mainFile(directory, target));
        }
        int taken = 0;
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            Path file = directory.resolve(entry.getValue()).normalize();
            if (file.startsWith(directory) && Files.isRegularFile(file) && isModule(directory, file, module, types)) {
                names.put(entry.getKey(), base + directory.relativize(file).toString().replace('\\', '/'));
                taken++;
            }
        }
        if (taken == 0) {
            // its modules, which a file in the CommonJS format may require, are copied if one does
            Map<String, Path> modules = new LinkedHashMap<>();
            for (String file : moduleFiles) {
                modules.put(base + file, directory.resolve(file));
            }
            uncopied.put(base, modules);
            if (!addCommonJs(name, directory, description, base, names)) {
                leftOut.add(name + ": no entry in a module format");
            }
            return;
        }
        for (String file : moduleFiles) {
            files.put(base + file, directory.resolve(file));
        }
    }

    // Takes a package whose entries are files in the CommonJS format, with the files they require
    private boolean addCommonJs(String name, Path directory, JsonNode description, String base, Map<String, String> names) throws IOException {
        CommonJsModules modules = new CommonJsModules(name, directory, base);
        Map<String, String> entries = new LinkedHashMap<>();
        JsonNode exports = description.get(EXPORTS);
        if (exports != null && exports.isObject() && exports.entries().iterator().hasNext() && exports.entries().iterator().next().getKey().startsWith(".")) {
            for (Map.Entry<String, JsonNode> export : exports.entries()) {
                String target = export.getValue().isNull() || export.getKey().contains("*") ? null : target(export.getValue(), COMMON_JS_CONDITIONS);
                if (target != null) {
                    entries.put(export.getKey().equals(".") ? name : name + export.getKey().substring(1), target);
                }
            }
        } else {
            String target = exports != null ? target(exports, COMMON_JS_CONDITIONS) : null;
            if (target == null) {
                target = text(description.get("main"));
            }
            entries.put(name, target == null ? "index" : target);
        }
        Map<String, Path> found = new LinkedHashMap<>();
        entries.forEach((entry, target) -> {
            Path file = modules.resolve(target);
            if (file != null && COMMON_JS_FILE.matcher(file.getFileName().toString()).matches()) {
                found.put(entry, file);
            }
        });
        commonJs.put(modules, found.values());
        found.forEach((entry, file) -> names.put(entry, modules.entryPath(file)));
        return !found.isEmpty();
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
                if (!isHidden(subpath, key, hidden)) {
                    entries.putIfAbsent(name + subpath.substring(1), file);
                }
            }
        }
    }

    // Whether an export that is null hides a subpath a pattern matches: one named in full, or a pattern that says as
    // much before its * as the pattern, which Node.js then matches the subpath by, wherever either is written
    private static boolean isHidden(String subpath, String pattern, List<String> hidden) {
        for (String key : hidden) {
            int star = key.indexOf('*');
            if (star < 0 ? key.equals(subpath)
                : star >= pattern.indexOf('*') && subpath.length() >= key.length() - 1 && subpath.startsWith(key.substring(0, star))
                    && subpath.endsWith(key.substring(star + 1))) {
                return true;
            }
        }
        return false;
    }

    // What an export stands for: a file, the first of the conditions that selects one, or the first of a list of
    // alternatives that does
    private static @Nullable String target(JsonNode export) {
        return target(export, CONDITIONS);
    }

    private static @Nullable String target(JsonNode export, List<String> conditions) {
        if (export.isString()) {
            return export.getStringValue();
        }
        if (export.isArray()) {
            for (JsonNode alternative : export.values()) {
                String target = target(alternative, conditions);
                if (target != null) {
                    return target;
                }
            }
            return null;
        }
        if (export.isObject()) {
            for (String condition : conditions) {
                JsonNode selected = export.get(condition);
                String target = selected == null ? null : target(selected, conditions);
                if (target != null) {
                    return target;
                }
            }
        }
        return null;
    }

    // Whether a file is a module the run time can import: .mjs always, .js where the nearest package.json says the
    // files are, that of the package or one of a directory below it, as Node.js decides
    private static boolean isModule(Path top, Path file, boolean modulePackage, Map<Path, Optional<Boolean>> types) throws IOException {
        String name = file.getFileName().toString();
        if (name.endsWith(".mjs")) {
            return true;
        }
        if (!name.endsWith(".js")) {
            return false;
        }
        for (Path directory = file.getParent(); directory != null && directory.startsWith(top) && !directory.equals(top); directory = directory.getParent()) {
            Optional<Boolean> type;
            if (types.containsKey(directory)) {
                type = types.get(directory);
            } else {
                JsonNode description = manifest(directory);
                type = description == null ? Optional.empty() : Optional.of(MODULE.equals(text(description.get("type"))));
                types.put(directory, type);
            }
            if (type.isPresent()) {
                return type.get();
            }
        }
        return modulePackage;
    }

    // The file the main or the module of a package names, where it names it without its ending, as Node.js finds it
    private static String mainFile(Path directory, String target) {
        if (Files.isRegularFile(directory.resolve(target))) {
            return target;
        }
        for (String ending : MAIN_ENDINGS) {
            if (Files.isRegularFile(directory.resolve(target + ending))) {
                return target + ending;
            }
        }
        return target;
    }

    private static @Nullable String text(@Nullable JsonNode node) {
        return node != null && node.isString() ? node.getStringValue() : null;
    }

    /**
     * The mapper of the descriptions of the packages, looked up once.
     */
    private static final class Mapper {
        static final JsonMapper INSTANCE = JsonMapper.createDefault();
    }
}
