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
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModelFile;
import io.micronaut.typescript.typings.JavaApiTypings;
import io.micronaut.typescript.typings.JavadocReader;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads compiled TypeScript libraries from classpath JARs and class directories, computes
 * {@link ClassDeclarations} and SHA-256 digests for Java API typings caching, and manages
 * {@code node_modules} links and installation fingerprints.
 */
@Internal
final class TypeScriptLibraryReader {

    private static final String AND = " and ";
    private static final String CLASS_SUFFIX = ".class";
    private static final String PACKAGE_JSON = "package.json";
    // The classes of the JDK that are declared beside those of the class path, which cannot be listed for the JDK
    private static final List<String> JDK_CLASSES = List.of("java.lang.Runnable", "java.util.function.Function",
        "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.IllegalStateException");
    // beside the declarations of the Java API: what they were written from, and the functional interfaces they declare
    private static final String DECLARED_RECORD = "declared.record";
    // the files a package manager keeps in the directory it installs into, and writes whenever it installs
    private static final List<String> INSTALLATIONS = List.of(".package-lock.json", ".modules.yaml", ".yarn-state.yml", ".yarn-integrity");
    // what cmd.exe reads as its own in an argument Java does not quote, one without a space, or in quotes as well
    private static final String CMD_CHARACTERS = "\"%!^&|<>";
    private static final int JUNCTION_TIMEOUT_SECONDS = 30;
    private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"");

    private TypeScriptLibraryReader() {
    }

    // The sources of every directory, by their path below it
    static Map<String, String> sources(List<Path> directories) throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        for (Path directory : directories) {
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.filter(candidate -> candidate.toString().endsWith(".ts")).sorted().toList()) {
                    // of two directories with a source of the same path, the first has it, as a message names it
                    sources.putIfAbsent(directory.relativize(file).toString().replace(File.separatorChar, '/'), Files.readString(file));
                }
            }
        }
        return sources;
    }

    // Keeps beside the classes what a later compilation needs of the sources: the declarations the compiler wrote
    // for each, which say nothing of what is private to it, and the model. A test file is no part of what others
    // import from.
    static void keep(Map<String, String> sources, TypeScriptCompiler.Result compiled, Path project, Path output, @Nullable String name) throws IOException {
        Path sourceRoot = project.resolve(TypeScriptCompiler.SOURCE_DIRECTORY);
        Map<String, TypeScriptModel.Module> model = new LinkedHashMap<>();
        for (TypeScriptModel.Module module : compiled.modules()) {
            String path = sourceRoot.relativize(Path.of(module.fileName())).toString().replace(File.separatorChar, '/');
            String source = sources.get(path);
            if (source == null || TypeScriptCompile.isVitestFile(path)) {
                continue;
            }
            // a source for which the compiler wrote none is kept as it is: one that holds nothing but declarations
            String declarations = compiled.declarations().get(path);
            Path kept = output.resolve(TypeScriptCompile.DECLARATIONS + (declarations == null ? path : TypeScriptCompiler.declarationPath(path)));
            Files.createDirectories(kept.getParent());
            Files.writeString(kept, declarations == null ? source : declarations);
            model.put(path, module);
        }
        Path file = output.resolve(TypeScriptCompile.MODEL);
        Files.createDirectories(file.getParent());
        Files.writeString(file, TypeScriptModelFile.write(model));
        if (name != null) {
            Files.writeString(output.resolve(TypeScriptCompile.LIBRARY_NAME), name);
            // where the run time finds the module behind each name
            StringBuilder imports = new StringBuilder();
            names(name, compiled.declarations().keySet()).forEach((imported, path) -> imports.append(imported).append(" /").append(path).append(".js\n"));
            Files.writeString(output.resolve(NpmPackages.IMPORTS_FILE), imports);
        }
    }

    // The names the sources of a library are imported by, each with the path of the source without its ending
    static Map<String, String> names(String library, Collection<String> paths) {
        Map<String, String> names = new LinkedHashMap<>();
        for (String path : paths) {
            if (TypeScriptCompile.isVitestFile(path)) {
                continue;
            }
            String module = path.replaceFirst("(?:\\.d)?\\.ts$", "");
            names.put(library + "/" + module, module);
            if (module.equals("index")) {
                names.put(library, module);
            } else if (module.endsWith("/index")) {
                names.put(library + "/" + module.substring(0, module.length() - "/index".length()), module);
            }
        }
        return names;
    }

    /**
     * Reads what is kept beside the classes of a class path of the TypeScript sources they were written for.
     *
     * @param classpath Jars and directories of classes
     * @param warnings Receives what the build is to be told: an entry whose model this build does not read, and
     *     declarations that two entries have and that are not the same in both
     * @return The declarations by the path they are imported by, and the model of each source by the same path
     * @throws IOException If an entry cannot be read
     */
    static TypeScriptCompile.Library compiledBefore(List<Path> classpath, List<String> warnings) throws IOException {
        Map<String, String> found = new LinkedHashMap<>();
        Map<String, TypeScriptModel.Module> model = new LinkedHashMap<>();
        Map<String, Path> origins = new LinkedHashMap<>();
        Map<String, JavaType> javaTypes = new LinkedHashMap<>();
        Map<String, String> packageNames = new LinkedHashMap<>();
        for (Path entry : classpath) {
            Kept kept = kept(entry);
            if (kept.declarations().isEmpty()) {
                continue;
            }
            if (kept.name() != null) {
                names(kept.name(), kept.declarations().keySet()).forEach(packageNames::putIfAbsent);
            }
            // Two libraries that both name a shape of a third each write its Java type. That is one type while one
            // release wrote both, and otherwise the first of the class path is loaded for both.
            Map<Path, List<String>> unlike = new LinkedHashMap<>();
            for (JavaType type : kept.javaTypes()) {
                JavaType first = javaTypes.putIfAbsent(type.name(), type);
                if (first != null && first.checksum() != type.checksum()) {
                    unlike.computeIfAbsent(first.entry(), ignored -> new ArrayList<>()).add(type.name());
                }
            }
            unlike.forEach((first, names) -> warnings.add(first.getFileName() + AND + entry.getFileName() + " both have the Java type " + names.get(0)
                + (names.size() > 1 ? AND + (names.size() - 1) + " more" : "") + ", and not the same: the one of " + first.getFileName()
                + " is loaded, which is first on the class path. Compile both with one release of Micronaut"));
            // the model is written by the path of a source, and the declarations of books.ts are in books.d.ts
            Map<String, TypeScriptModel.Module> modules = new LinkedHashMap<>();
            kept.model().forEach((source, module) -> modules.put(kept.declarations().containsKey(source) ? source : TypeScriptCompiler.declarationPath(source), module));
            if (!modules.keySet().containsAll(kept.declarations().keySet())) {
                warnings.add(entry.getFileName() + " keeps the declarations of its TypeScript sources without a model of them that this build reads. Its types "
                    + "are read from the declarations, which do not say what is data, a bean or an annotation. Compile it with this release of Micronaut");
            }
            // the first entry of a class path that has a path is the one that counts, as for a class
            Map<Path, List<String>> different = new LinkedHashMap<>();
            kept.declarations().forEach((path, text) -> {
                String first = found.putIfAbsent(path, text);
                if (first == null) {
                    origins.put(path, entry);
                    TypeScriptModel.Module module = modules.get(path);
                    if (module != null) {
                        model.put(path, module);
                    }
                } else if (!first.equals(text)) {
                    different.computeIfAbsent(origins.get(path), ignored -> new ArrayList<>()).add(path);
                }
            });
            different.forEach((first, paths) -> warnings.add(first.getFileName() + AND + entry.getFileName() + " both have the TypeScript declarations "
                + paths.get(0) + (paths.size() > 1 ? AND + (paths.size() - 1) + " more" : "") + ", and not the same: those of " + first.getFileName()
                + " are read, which is first on the class path"));
        }
        return new TypeScriptCompile.Library(found, model, packageNames);
    }

    // What one entry of a class path keeps: a directory of classes, or a jar
    private static Kept kept(Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            Path kept = entry.resolve(TypeScriptCompile.DECLARATIONS);
            if (!Files.isDirectory(kept)) {
                return Kept.NONE;
            }
            Path model = entry.resolve(TypeScriptCompile.MODEL);
            List<JavaType> javaTypes = new ArrayList<>();
            try (Stream<Path> files = Files.walk(entry)) {
                for (Path file : files.filter(candidate -> candidate.toString().endsWith(CLASS_SUFFIX)).sorted().toList()) {
                    String name = entry.relativize(file).toString().replace(File.separatorChar, '/');
                    if (!name.startsWith("META-INF/")) {
                        CRC32 checksum = new CRC32();
                        checksum.update(Files.readAllBytes(file));
                        javaTypes.add(new JavaType(name.substring(0, name.length() - CLASS_SUFFIX.length()).replace('/', '.'), entry, checksum.getValue()));
                    }
                }
            }
            Path named = entry.resolve(TypeScriptCompile.LIBRARY_NAME);
            return new Kept(sources(List.of(kept)), Files.isRegularFile(model) ? TypeScriptModelFile.read(Files.readString(model)) : Map.of(), javaTypes,
                Files.isRegularFile(named) ? Files.readString(named).strip() : null);
        }
        if (!Files.isRegularFile(entry) || !entry.getFileName().toString().endsWith(".jar")) {
            return Kept.NONE;
        }
        Map<String, String> declarations = new LinkedHashMap<>();
        Map<String, TypeScriptModel.Module> model = Map.of();
        List<JavaType> javaTypes = new ArrayList<>();
        String libraryName = null;
        try (ZipFile jar = new ZipFile(entry.toFile())) {
            if (jar.getEntry(TypeScriptCompile.MODEL) == null && jar.stream().noneMatch(candidate -> candidate.getName().startsWith(TypeScriptCompile.DECLARATIONS))) {
                return Kept.NONE;
            }
            for (ZipEntry file : jar.stream().filter(candidate -> candidate.getName().endsWith(CLASS_SUFFIX) && !candidate.getName().startsWith("META-INF/")).toList()) {
                String name = file.getName();
                javaTypes.add(new JavaType(name.substring(0, name.length() - CLASS_SUFFIX.length()).replace('/', '.'), entry, file.getCrc()));
            }
            for (ZipEntry file : jar.stream().filter(candidate -> !candidate.isDirectory() && candidate.getName().startsWith(TypeScriptCompile.DECLARATIONS)
                && candidate.getName().endsWith(".ts")).sorted(Comparator.comparing(ZipEntry::getName)).toList()) {
                try (InputStream stream = jar.getInputStream(file)) {
                    declarations.put(file.getName().substring(TypeScriptCompile.DECLARATIONS.length()), new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            ZipEntry kept = jar.getEntry(TypeScriptCompile.MODEL);
            if (kept != null) {
                try (InputStream stream = jar.getInputStream(kept)) {
                    model = TypeScriptModelFile.read(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            ZipEntry named = jar.getEntry(TypeScriptCompile.LIBRARY_NAME);
            if (named != null) {
                try (InputStream stream = jar.getInputStream(named)) {
                    libraryName = new String(stream.readAllBytes(), StandardCharsets.UTF_8).strip();
                }
            }
        }
        return new Kept(declarations, model, javaTypes, libraryName);
    }

    // Writes the declarations of the Java types TypeScript can import, where the configuration of the project
    // includes them
    static DeclaredApi declareJavaApi(Path project, Collection<String> sources, List<Path> classpath, List<String> packages,
                                      List<Path> documentation, TypeScriptCompile.@Nullable Session kept, boolean incremental) throws IOException {
        // of the JDK, the types the sources import and a few that every application meets
        Map<String, byte[]> jdkTypes = JavaApiTypings.jdkTypes(sources, JDK_CLASSES);
        List<byte[]> jdk = List.copyOf(jdkTypes.values());
        // a prefix selects the package it names and the ones below it, and a package a source imports is selected
        // whether it is named or not
        Set<String> imported = JavaApiTypings.importedPackages(sources);
        Predicate<String> selected = name -> imported.contains(name)
            || packages.stream().anyMatch(prefix -> (name + ".").startsWith(prefix.endsWith(".") ? prefix : prefix + "."));
        List<Path> present = classpath.stream().filter(Files::exists).toList();
        Path directory = project.resolve(".micronaut/types");
        // Reading the class path takes longer than the rest of a compilation. The compilations of a session read it
        // once for as long as it stays the same, and the sources import the same packages and types of the JDK.
        String read = kept == null && !incremental ? "" : declaredFrom(present, packages, imported, jdkTypes.keySet(), documentation);
        if (kept != null && Files.isRegularFile(directory.resolve("micronaut.d.ts"))) {
            Map<String, JavaApiTypings.FunctionType> functions = kept.declared(project, read);
            if (functions != null) {
                return new DeclaredApi(functions, read);
            }
        }
        // A JVM that compiles once, as a command of a build tool does, has no session: the declarations another
        // JVM wrote from the same class path, with the same tool, are the ones it would write
        String written = read.isEmpty() ? "" : digest(read + "\n" + TypeScriptJavaCompiler.tools());
        Map<String, JavaApiTypings.FunctionType> before = written.isEmpty() ? null : declaredBefore(directory, written);
        if (before != null) {
            if (kept != null) {
                kept.declared(project, read, before);
            }
            return new DeclaredApi(before, read);
        }
        List<Path> documented = documentation.stream().filter(Files::exists).toList();
        JavaApiTypings.Result declared = JavaApiTypings.generate(present, jdk, selected, documented.isEmpty() ? Map.of() : JavadocReader.read(documented, selected));
        declared.writeTo(directory);
        if (kept != null) {
            kept.declared(project, read, declared.functions());
        }
        if (!written.isEmpty()) {
            StringBuilder record = new StringBuilder(written).append('\n');
            new TreeMap<>(declared.functions()).forEach((name, function) -> record.append(name).append('\t').append(function.parameters()).append('\t').append(function.returns()).append('\n'));
            Files.writeString(directory.resolve(DECLARED_RECORD), record);
        }
        // the functional interfaces these declare a function for, which the run time is told of
        return new DeclaredApi(declared.functions(), read);
    }

    // What the declarations of a directory say of the functional interfaces, where they were written from what the
    // digest stands for; null where they were written from anything else, or are not all there
    private static @Nullable Map<String, JavaApiTypings.FunctionType> declaredBefore(Path directory, String written) throws IOException {
        Path record = directory.resolve(DECLARED_RECORD);
        if (!Files.isRegularFile(record) || !Files.isRegularFile(directory.resolve("micronaut.d.ts"))) {
            return null;
        }
        List<String> lines = Files.readAllLines(record);
        if (lines.isEmpty() || !lines.get(0).equals(written)) {
            return null;
        }
        Map<String, JavaApiTypings.FunctionType> functions = new LinkedHashMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] fields = line.split("\t");
            if (fields.length != 3) {
                return null;
            }
            try {
                functions.put(fields[0], new JavaApiTypings.FunctionType(Integer.parseInt(fields[1]), fields[2]));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return functions;
    }

    /**
     * @param text A text
     * @return Its SHA-256 digest, in hexadecimal: what tells the text from another
     */
    static String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // What the declarations of the Java API are written from, as a digest: the packages and the types of the JDK
    // that are declared, each jar by its size and time, and the classes of each directory as far as they declare
    // something: an edit of what a Java method does is no other class path to the TypeScript sources
    private static String declaredFrom(List<Path> present, List<String> packages, Set<String> imported, Set<String> jdkTypes,
                                       List<Path> documentation) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        digest.update((packages + "\n" + imported + "\n" + new TreeSet<>(jdkTypes) + "\n").getBytes(StandardCharsets.UTF_8));
        for (Path entry : present) {
            digest.update((entry + "\n").getBytes(StandardCharsets.UTF_8));
            if (Files.isDirectory(entry)) {
                try (Stream<Path> files = Files.walk(entry)) {
                    for (Path file : files.filter(candidate -> candidate.toString().endsWith(CLASS_SUFFIX)).sorted().toList()) {
                        digest.update((entry.relativize(file) + "\n").getBytes(StandardCharsets.UTF_8));
                        digest.update(ClassDeclarations.of(Files.readAllBytes(file)));
                    }
                }
            } else {
                digest.update((Files.size(entry) + " " + Files.getLastModifiedTime(entry).toMillis() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        }
        // and the sources their documentation is read from: declarations written without it are others
        for (Path sources : documentation) {
            if (Files.isRegularFile(sources)) {
                digest.update((sources + " " + Files.size(sources) + " " + Files.getLastModifiedTime(sources).toMillis() + "\n").getBytes(StandardCharsets.UTF_8));
            } else if (Files.isDirectory(sources)) {
                // each source of the directory, by its size and time: an edit of the documentation is another declaration
                digest.update((sources + "\n").getBytes(StandardCharsets.UTF_8));
                try (Stream<Path> files = Files.walk(sources)) {
                    for (Path file : files.filter(candidate -> candidate.toString().endsWith(".java")).sorted().toList()) {
                        digest.update((sources.relativize(file) + " " + Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis() + "\n")
                            .getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // Makes the node_modules directory of the project the one that was named, or removes it where none is. A link
    // that leads there already is left as it is: an editor that watches the project sees nothing happen. Windows
    // lets an administrator or a developer mode alone create a symbolic link, and anybody a junction.
    static void link(Path link, @Nullable Path target) throws IOException {
        if (target != null && Files.exists(link) && link.toRealPath().equals(target)) {
            return;
        }
        Files.deleteIfExists(link);
        if (target == null) {
            return;
        }
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ENGLISH).contains("windows")) {
                throw e;
            }
            junction(link, target, e);
        }
    }

    private static void junction(Path link, Path target, Exception refused) throws IOException {
        Process process = new ProcessBuilder(junctionCommand(link, target)).redirectErrorStream(true).start();
        String said;
        try {
            // what mklink says is a line, which the pipe holds until the process has ended
            if (!process.waitFor(JUNCTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("The npm packages of " + target + " could not be linked into the project the TypeScript compiler compiles: mklink did not end within "
                    + JUNCTION_TIMEOUT_SECONDS + " seconds", refused);
            }
            try (InputStream output = process.getInputStream()) {
                said = new String(output.readAllBytes(), StandardCharsets.UTF_8).strip();
            }
            if (process.exitValue() != 0) {
                throw new IOException("The npm packages of " + target + " could not be linked into the project the TypeScript compiler compiles, as a symbolic link ("
                    + refused.getMessage() + ") or as a junction (" + said + ")", refused);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while linking the npm packages of " + target, e);
        }
    }

    /**
     * @param link Where the junction is made
     * @param target The directory it leads to
     * @return The command that makes it. The command line is read by cmd.exe, which takes some characters as its own
     *     where Java does not quote the argument they are in, and others in quotes too: a path with one of those is
     *     refused, and not run.
     * @throws IOException If a path has such a character
     */
    static List<String> junctionCommand(Path link, Path target) throws IOException {
        for (Path path : List.of(link, target)) {
            String text = path.toString();
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c < ' ' || CMD_CHARACTERS.indexOf(c) >= 0) {
                    throw new IOException("The npm packages cannot be linked by a junction at " + text + ": cmd.exe, which makes one, takes the character '" + c
                        + "' of the path as its own. Name a directory whose path does not have it, or let this user create symbolic links");
                }
            }
        }
        return List.of("cmd", "/c", "mklink", "/J", link.toString(), target.toString());
    }

    static String installed(@Nullable Path nodeModules) {
        if (nodeModules == null || !Files.isDirectory(nodeModules)) {
            return "";
        }
        StringBuilder installed = new StringBuilder();
        for (String kept : INSTALLATIONS) {
            TypeScriptJavaCompiler.stampFile(nodeModules.resolve(kept), kept, installed);
        }
        try {
            for (Path entry : listed(nodeModules)) {
                String name = entry.getFileName().toString();
                if (name.startsWith("@")) {
                    // the packages of a scope
                    for (Path scoped : listed(entry)) {
                        TypeScriptJavaCompiler.stampFile(scoped.resolve(PACKAGE_JSON), name + "/" + scoped.getFileName(), installed);
                    }
                } else if (!name.startsWith(".")) {
                    TypeScriptJavaCompiler.stampFile(entry.resolve(PACKAGE_JSON), name, installed);
                }
            }
        } catch (IOException e) {
            installed.append(e).append('\n');
        }
        return installed.toString();
    }

    private static List<Path> listed(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.sorted().toList();
        }
    }

    /**
     * @param vitest The directory of the package
     * @return Its version, or null where its description says none
     * @throws IOException If the description cannot be read
     */
    static @Nullable String vitestVersion(Path vitest) throws IOException {
        Path description = vitest.resolve(PACKAGE_JSON);
        if (!Files.isRegularFile(description)) {
            return null;
        }
        // read without a JSON mapper, which need not be on the class path of the compilation. A package
        // as npm installs it has its version at the top
        Matcher matcher = VERSION.matcher(Files.readString(description));
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * Functional interface typings and their input digest from declaring the Java API.
     *
     * @param functions The functional interface signatures declared for TypeScript
     * @param digest The input digest representing what the declarations were written from
     */
    record DeclaredApi(Map<String, JavaApiTypings.FunctionType> functions, String digest) {
    }

    /**
     * What an entry of a class path keeps of the compilation that wrote its classes.
     *
     * @param declarations The declarations of the TypeScript sources, by their path below the source directory
     * @param model The model of the sources, by the path of each source, where it is kept in a form this build reads
     * @param javaTypes The classes of the entry
     * @param name The name of the package other sources import the sources from, or null
     */
    private record Kept(Map<String, String> declarations, Map<String, TypeScriptModel.Module> model, List<JavaType> javaTypes, @Nullable String name) {
        static final Kept NONE = new Kept(Map.of(), Map.of(), List.of(), null);
    }

    /**
     * A class of an entry of the class path.
     *
     * @param name Its name
     * @param entry The entry
     * @param checksum The checksum of the class file
     */
    private record JavaType(String name, Path entry, long checksum) {
    }
}
