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
import io.micronaut.typescript.compiler.TypeScriptCompilationException;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Compiles the TypeScript sources of one or more directories into a directory of classes: the Java types that stand
 * for the TypeScript ones, their bean definitions, and the JavaScript the run time loads. It is what a task of a
 * build runs for a source set, after the Java classes of that source set are compiled.
 *
 * <p>A source is named by its path below the directory it is in, and that path is its Java package: the classes of
 * {@code example/hello.ts} are in the package {@code example}.</p>
 *
 * <p>The work happens in three steps. Declarations of the Java API of the class path are written for the TypeScript
 * compiler. The TypeScript compiler checks the sources and emits their JavaScript. The Java compiler then runs with
 * the processors of the class path and the one that turns the model of the TypeScript sources into Java.</p>
 */
@Experimental
public final class TypeScriptCompile {

    /**
     * The packages whose Java types are declared for TypeScript when none are named.
     */
    public static final List<String> DEFAULT_PACKAGES = List.of("io.micronaut.", "jakarta.", "java.");

    /**
     * Where the TypeScript sources of a compilation are kept beside its classes, each by its path below the source
     * directory. Sources that are compiled against those classes later, the tests of an application or an
     * application that uses a library, import from them and have to know what they declare.
     */
    public static final String SOURCES = "META-INF/micronaut/typescript/sources/";

    /**
     * What is written beside the classes about the compilation that wrote them: under {@link #COMPILER}, the release
     * of the TypeScript compiler. A later compilation reads the sources that are kept with its own compiler, and
     * says so where that is another one.
     */
    public static final String COMPILED_WITH = "META-INF/micronaut/typescript/compiled.properties";

    /**
     * The name the release of the TypeScript compiler is written under.
     */
    public static final String COMPILER = "typescript";

    // The classes of the JDK that are declared beside those of the class path, which cannot be listed for the JDK
    private static final List<String> JDK_CLASSES = List.of("java.lang.Runnable", "java.util.function.Function",
        "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.IllegalStateException");

    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    private static final String TRIGGER_PACKAGE = "micronaut_typescript_build";
    private static final String TRIGGER = "Sources";

    private final Path tsc;
    private final List<Path> sourceDirectories;
    private final List<Path> libraryDirectories;
    private final List<Path> classpath;
    private final Path output;
    private final Path work;
    private final List<String> packages;
    private final List<String> options;
    private @Nullable Path nodeModules;

    /**
     * @param tsc The executable of the TypeScript compiler
     * @param sourceDirectories The directories of the sources
     * @param libraryDirectories The directories of TypeScript sources that were compiled before and that the sources
     *     may import from, such as those of an application for its tests. Their classes are on the class path.
     * @param classpath What the sources are compiled against: jars and directories of classes
     * @param output The directory the classes and resources are written to
     * @param work A directory the compilation keeps to itself, for the declarations and the emitted JavaScript
     * @param packages The prefixes of the Java packages whose types TypeScript can import
     * @param options The options of the processors, each as {@code -Aname=value}
     */
    public TypeScriptCompile(Path tsc, List<Path> sourceDirectories, List<Path> libraryDirectories, List<Path> classpath, Path output, Path work,
                             List<String> packages, List<String> options) {
        this.tsc = tsc;
        this.sourceDirectories = List.copyOf(sourceDirectories);
        this.libraryDirectories = List.copyOf(libraryDirectories);
        this.classpath = List.copyOf(classpath);
        this.output = output;
        this.work = work;
        this.packages = List.copyOf(packages);
        this.options = List.copyOf(options);
    }

    /**
     * Names the directory of the npm packages of the project. The TypeScript compiler finds the declarations of a
     * package there, such as those of {@code vitest}. Without it the test files written against Vitest are left
     * out of the compilation, since they import what the compiler could not find.
     *
     * @param nodeModules The {@code node_modules} directory
     * @return This compilation
     */
    public TypeScriptCompile nodeModules(Path nodeModules) {
        this.nodeModules = nodeModules;
        return this;
    }

    /**
     * Runs a compilation from the command line. The arguments are {@code --tsc}, {@code --sources},
     * {@code --classpath}, {@code --output} and {@code --work}, each followed by its value, lists in the form of a
     * class path. {@code --library} takes the directories of sources compiled before, which the sources may import
     * from. {@code --node-modules} takes the directory of the npm packages of the project. {@code --packages} takes
     * the prefixes of the Java packages to declare, separated by commas. An
     * argument that starts with {@code -A} is an option of the processors.
     *
     * @param args The arguments
     */
    public static void main(String[] args) {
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
        String packages = named.get("packages");
        String library = named.get("library");
        TypeScriptCompile compile = new TypeScriptCompile(
            Path.of(required(named, "tsc")),
            paths(required(named, "sources")),
            library == null ? List.of() : paths(library),
            paths(required(named, "classpath")),
            Path.of(required(named, "output")),
            Path.of(required(named, "work")),
            packages == null ? DEFAULT_PACKAGES : entries(packages, ","),
            options
        );
        String nodeModules = named.get("node-modules");
        if (nodeModules != null) {
            compile.nodeModules(Path.of(nodeModules));
        }
        if (!compile.run(System.err)) {
            System.exit(1);
        }
    }

    /**
     * Compiles the sources.
     *
     * @param messages Receives the errors and warnings
     * @return Whether the sources compiled
     */
    public boolean run(PrintStream messages) {
        try {
            Map<String, String> sources = sources(sourceDirectories);
            Path packages = nodeModules;
            if (packages == null) {
                // a test file written against Vitest imports the package, which the compiler has nowhere to find
                List<String> tests = sources.keySet().stream().filter(TypeScriptCompile::isVitestFile).toList();
                if (!tests.isEmpty()) {
                    messages.println("warning: " + tests.size() + " test file(s) written against Vitest are not compiled, since no node_modules directory is named: " + tests);
                    sources.keySet().removeAll(tests);
                }
            }
            if (sources.isEmpty()) {
                return true;
            }
            // the sources that were compiled before: those kept beside the classes of the class path, and those of
            // the directories that are named
            List<String> warnings = new ArrayList<>();
            Map<String, String> library = compiledBefore(classpath, TscApiClient.COMPILER_VERSION, warnings);
            warnings.forEach(warning -> messages.println("warning: " + warning));
            library.putAll(sources(libraryDirectories));
            // a source of the same path is the one being compiled
            library.keySet().removeAll(sources.keySet());
            Path project = Files.createDirectories(work).toRealPath();
            // the compiler looks for a package in the node_modules directory of the project it compiles
            Path link = project.resolve("node_modules");
            Files.deleteIfExists(link);
            Path declarations = project.resolve(".micronaut/types");
            Files.deleteIfExists(declarations.resolve("micronaut-test.d.ts"));
            if (packages != null) {
                Files.createSymbolicLink(link, packages.toRealPath());
            }
            declareJavaApi(project);
            if (packages != null && Files.isDirectory(packages.resolve("vitest"))) {
                JavaApiTypings.writeTestModule(declarations);
            }
            TypeScriptCompiler.Result compiled;
            try (TypeScriptCompiler compiler = TypeScriptCompiler.start(tsc, project)) {
                compiled = compiler.compile(sources, library);
            } catch (TypeScriptCompilationException e) {
                e.getErrors().forEach(messages::println);
                return false;
            }
            if (!process(compiled, messages)) {
                return false;
            }
            keep(sources);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Keeps the sources beside the classes that were written for them. A test file is no part of what others
    // import from.
    private void keep(Map<String, String> sources) throws IOException {
        for (Map.Entry<String, String> source : sources.entrySet()) {
            if (isVitestFile(source.getKey())) {
                continue;
            }
            Path kept = output.resolve(SOURCES + source.getKey());
            Files.createDirectories(kept.getParent());
            Files.writeString(kept, source.getValue());
        }
        Path compiledWith = output.resolve(COMPILED_WITH);
        Files.createDirectories(compiledWith.getParent());
        Files.writeString(compiledWith, COMPILER + "=" + TscApiClient.COMPILER_VERSION + "\n");
    }

    /**
     * Reads the TypeScript sources that are kept beside the classes of a class path.
     *
     * @param classpath Jars and directories of classes
     * @param compiler The release of the TypeScript compiler that is to read the sources
     * @param warnings Receives what the build is to be told: an entry that was compiled with another release of the
     *     compiler, and a source that two entries have and that is not the same in both
     * @return The sources by their path below the source directory they were compiled from
     * @throws IOException If an entry cannot be read
     */
    static Map<String, String> compiledBefore(List<Path> classpath, String compiler, List<String> warnings) throws IOException {
        Map<String, String> found = new LinkedHashMap<>();
        Map<String, Path> origins = new LinkedHashMap<>();
        for (Path entry : classpath) {
            Kept kept = kept(entry);
            if (kept.sources().isEmpty()) {
                continue;
            }
            if (kept.compiler() != null && !release(kept.compiler()).equals(release(compiler))) {
                warnings.add(entry.getFileName() + " was compiled with TypeScript " + kept.compiler() + ", and its TypeScript sources are read with TypeScript "
                    + compiler + ": a type they leave to the compiler may be read as another one than its Java type was written for");
            }
            // the first entry of a class path that has a source is the one that counts, as for a class
            Map<Path, List<String>> different = new LinkedHashMap<>();
            kept.sources().forEach((path, text) -> {
                String first = found.putIfAbsent(path, text);
                if (first == null) {
                    origins.put(path, entry);
                } else if (!first.equals(text)) {
                    different.computeIfAbsent(origins.get(path), ignored -> new ArrayList<>()).add(path);
                }
            });
            different.forEach((first, paths) -> warnings.add(first.getFileName() + " and " + entry.getFileName() + " both have the TypeScript source "
                + paths.get(0) + (paths.size() > 1 ? " and " + (paths.size() - 1) + " more" : "") + ", and not the same: the one of " + first.getFileName()
                + " is read, which is first on the class path"));
        }
        return found;
    }

    // What one entry of a class path keeps: a directory of classes, or a jar
    private static Kept kept(Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            Path kept = entry.resolve(SOURCES);
            if (!Files.isDirectory(kept)) {
                return Kept.NONE;
            }
            Path compiledWith = entry.resolve(COMPILED_WITH);
            return new Kept(sources(List.of(kept)), Files.isRegularFile(compiledWith) ? compiler(Files.readString(compiledWith)) : null);
        }
        if (!Files.isRegularFile(entry) || !entry.getFileName().toString().endsWith(".jar")) {
            return Kept.NONE;
        }
        Map<String, String> sources = new LinkedHashMap<>();
        String compiler = null;
        try (ZipFile jar = new ZipFile(entry.toFile())) {
            for (ZipEntry file : jar.stream().filter(candidate -> !candidate.isDirectory() && candidate.getName().startsWith(SOURCES)
                && candidate.getName().endsWith(".ts")).sorted(Comparator.comparing(ZipEntry::getName)).toList()) {
                try (InputStream stream = jar.getInputStream(file)) {
                    sources.put(file.getName().substring(SOURCES.length()), new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            ZipEntry compiledWith = jar.getEntry(COMPILED_WITH);
            if (compiledWith != null) {
                try (InputStream stream = jar.getInputStream(compiledWith)) {
                    compiler = compiler(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        return new Kept(sources, compiler);
    }

    private static @Nullable String compiler(String compiledWith) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = new StringReader(compiledWith)) {
            properties.load(reader);
        }
        return properties.getProperty(COMPILER);
    }

    // The release a version is of, as far as it decides what the compiler infers: 7.1 of 7.1.0-beta and of 7.1.3
    private static String release(String version) {
        int minor = version.indexOf('.');
        int patch = minor < 0 ? -1 : version.indexOf('.', minor + 1);
        return patch < 0 ? version : version.substring(0, patch);
    }

    // The sources of every directory, by their path below it
    private static Map<String, String> sources(List<Path> directories) throws IOException {
        Map<String, String> sources = new LinkedHashMap<>();
        for (Path directory : directories) {
            if (!Files.isDirectory(directory)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.filter(candidate -> candidate.toString().endsWith(".ts")).sorted().toList()) {
                    sources.put(directory.relativize(file).toString().replace(File.separatorChar, '/'), Files.readString(file));
                }
            }
        }
        return sources;
    }

    // Writes the declarations of the Java types TypeScript can import, where the configuration of the project
    // includes them
    private void declareJavaApi(Path project) throws IOException {
        List<byte[]> jdk = new ArrayList<>();
        for (String name : JDK_CLASSES) {
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(name.replace('.', '/') + ".class")) {
                if (stream != null) {
                    jdk.add(stream.readAllBytes());
                }
            }
        }
        // a prefix selects the package it names and the ones below it
        Predicate<String> selected = name -> packages.stream().anyMatch(prefix -> (name + ".").startsWith(prefix.endsWith(".") ? prefix : prefix + "."));
        List<Path> present = classpath.stream().filter(Files::exists).toList();
        JavaApiTypings.generate(present, jdk, selected, Map.of()).writeTo(project.resolve(".micronaut/types"));
    }

    // Runs the Java compiler on nothing but a source to start on, with the processors of the class path and the one
    // that writes the Java types of the TypeScript sources
    private boolean process(TypeScriptCompiler.Result compiled, PrintStream messages) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            messages.println("The TypeScript sources are compiled with the Java compiler, which this Java runtime does not have");
            return false;
        }
        Files.createDirectories(output);
        // the Java sources of the generated types are kept beside the other work, out of what is packaged
        Path generated = Files.createDirectories(work.resolve("java"));
        List<Processor> processors = new ArrayList<>();
        ServiceLoader.load(Processor.class, TypeScriptCompile.class.getClassLoader()).forEach(processors::add);
        processors.add(new TypeScriptBeanDefinitionProcessor(compiled, null));
        List<String> arguments = new ArrayList<>(List.of("-d", output.toString(), "-s", generated.toString(), "-parameters", "-nowarn"));
        if (!classpath.isEmpty()) {
            arguments.add("-classpath");
            arguments.add(String.join(File.pathSeparator, classpath.stream().map(Path::toString).toList()));
        }
        arguments.addAll(options);
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        boolean compiledJava;
        try (StandardJavaFileManager files = compiler.getStandardFileManager(diagnostics, Locale.ENGLISH, StandardCharsets.UTF_8)) {
            JavaCompiler.CompilationTask task = compiler.getTask(null, files, diagnostics, arguments, null, List.of(new Trigger()));
            task.setProcessors(processors);
            compiledJava = task.call();
        }
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR || diagnostic.getKind() == Diagnostic.Kind.WARNING
                || diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING) {
                messages.println(diagnostic.getKind().name().toLowerCase(Locale.ENGLISH) + ": " + diagnostic.getMessage(Locale.ENGLISH));
            }
        }
        // the class of the source the compiler started on is not part of what was compiled
        Path trigger = output.resolve(TRIGGER_PACKAGE);
        Files.deleteIfExists(trigger.resolve(TRIGGER + ".class"));
        try (Stream<Path> left = Files.isDirectory(trigger) ? Files.list(trigger) : Stream.empty()) {
            if (left.findAny().isEmpty()) {
                Files.deleteIfExists(trigger);
            }
        }
        return compiledJava;
    }

    private static boolean isVitestFile(String path) {
        return path.endsWith(".test.ts") || path.endsWith(".spec.ts");
    }

    private static List<Path> paths(String list) {
        return entries(list, File.pathSeparator).stream().map(Path::of).toList();
    }

    // The entries of a list, without the empty ones
    private static List<String> entries(String list, String separator) {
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
     * What an entry of a class path keeps of the compilation that wrote its classes.
     *
     * @param sources The TypeScript sources, by their path below the source directory
     * @param compiler The release of the TypeScript compiler they were compiled with, where it is written
     */
    private record Kept(Map<String, String> sources, @Nullable String compiler) {
        static final Kept NONE = new Kept(Map.of(), null);
    }

    // The one Java source of a compilation
    private static final class Trigger extends SimpleJavaFileObject {

        Trigger() {
            super(URI.create("string:///" + TRIGGER_PACKAGE + "/" + TRIGGER + ".java"), Kind.SOURCE);
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return "package " + TRIGGER_PACKAGE + "; final class " + TRIGGER + " { }";
        }
    }
}
