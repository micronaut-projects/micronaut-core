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
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModelFile;

import io.micronaut.typescript.processing.TypeScriptBeanDefinitionProcessor;
import io.micronaut.typescript.processing.TypeScriptIncrement;
import io.micronaut.typescript.typings.JavaApiTypings;
import io.micronaut.typescript.typings.JavadocReader;
import io.micronaut.typescript.typings.NodeTypings;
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

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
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
     * The packages whose Java types are declared for TypeScript when none are named, beside those the sources import.
     */
    public static final List<String> DEFAULT_PACKAGES = List.of("io.micronaut.", "jakarta.", "java.");

    /**
     * Where the declarations of the TypeScript sources of a compilation are kept beside its classes: for the source
     * {@code app/books.ts} the file {@code app/books.d.ts}, as the TypeScript compiler writes it. Sources that are
     * compiled against those classes later, the tests of an application or an application that uses a library,
     * import from them. The declarations say what a source exports and nothing of how: not what a method does, and
     * of what is private no more than its name.
     */
    public static final String DECLARATIONS = "META-INF/micronaut/typescript/declarations/";

    /**
     * Where the model of the sources of a compilation is kept beside its classes, as a
     * {@link TypeScriptModelFile file}: what each type of the sources was taken to be when its Java type was
     * written, decorators included, which the declarations do not say. A later compilation that imports from the
     * sources reads it there, and does not work it out again.
     */
    public static final String MODEL = "META-INF/micronaut/typescript/model.json";

    // the name of the package other sources import the sources of the compilation from
    static final String NAME = "META-INF/micronaut/typescript/library.name";

    // The classes of the JDK that are declared beside those of the class path, which cannot be listed for the JDK
    private static final List<String> JDK_CLASSES = List.of("java.lang.Runnable", "java.util.function.Function",
        "java.lang.Throwable", "java.lang.Exception", "java.lang.RuntimeException", "java.lang.IllegalStateException");

    // The Java compiler needs a source to start on: the Java types of the TypeScript ones are written while it runs
    // the code the Java compiler gives a warning that a processor printed
    private static final String PROCESSOR_WARNING = "compiler.warn.proc.messager";
    private static final String TRIGGER_PACKAGE = "micronaut_typescript_build";
    private static final String TRIGGER = "Sources";
    // the version of Vitest whose internals the run time uses (BL33), and where a package says its own
    private static final String VITEST_MAJOR = "5";
    // what cmd.exe reads as its own in an argument Java does not quote, one without a space, or in quotes as well
    private static final String CMD_CHARACTERS = "\"%!^&|<>";
    private static final int JUNCTION_TIMEOUT_SECONDS = 30;
    private static final Pattern PACKAGE_NAME = Pattern.compile("(?:@[a-z0-9][\\w.-]*/)?[a-z0-9][\\w.-]*");
    private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"");

    // the files a package manager keeps in the directory it installs into, and writes whenever it installs
    private static final List<String> INSTALLATIONS = List.of(".package-lock.json", ".modules.yaml", ".yarn-state.yml", ".yarn-integrity");
    // what names the processors, the visitors and what changes the annotations they read, in what loads them
    private static final List<String> SERVICES = List.of(
        "META-INF/services/javax.annotation.processing.Processor",
        "META-INF/services/io.micronaut.inject.visitor.TypeElementVisitor",
        "META-INF/micronaut/io.micronaut.inject.visitor.TypeElementVisitor",
        "META-INF/services/io.micronaut.inject.visitor.PackageElementVisitor",
        "META-INF/micronaut/io.micronaut.inject.visitor.PackageElementVisitor",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationMapper",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationMapper",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationTransformer",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationTransformer",
        "META-INF/services/io.micronaut.inject.annotation.AnnotationRemapper",
        "META-INF/micronaut/io.micronaut.inject.annotation.AnnotationRemapper"
    );

    // beside the declarations of the Java API: what they were written from, and the functional interfaces they declare
    private static final String DECLARED_RECORD = "declared.record";

    private final Path tsc;
    private final List<Path> sourceDirectories;

    private final List<Path> classpath;
    private final Path output;
    private final Path work;
    private final List<String> packages;
    private final List<String> options;
    private @Nullable Path nodeModules;
    private @Nullable String name;
    private @Nullable Session session;
    private @Nullable Path testsIn;
    private List<Path> documentation = List.of();
    private boolean incremental;
    private boolean sourceMaps;
    // a digest of what the declarations of the Java API were written from, once they are written
    private String declared = "";
    private List<String> compiledSources = List.of();
    private @Nullable Changes changes;

    /**
     * @param tsc The executable of the TypeScript compiler
     * @param sourceDirectories The directories of the sources
     * @param classpath What the sources are compiled against: jars and directories of classes. What an entry keeps
     *     of TypeScript sources that were compiled before, such as those of an application for its tests, is what
     *     the sources may import from.
     * @param output The directory the classes and resources are written to
     * @param work A directory the compilation keeps to itself, for the declarations and the emitted JavaScript
     * @param packages The prefixes of the Java packages whose types TypeScript can import
     * @param options The options of the processors, each as {@code -Aname=value}
     */
    public TypeScriptCompile(Path tsc, List<Path> sourceDirectories, List<Path> classpath, Path output, Path work, List<String> packages,
                             List<String> options) {
        this.tsc = tsc;
        this.sourceDirectories = List.copyOf(sourceDirectories);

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
     * Names the package an application imports the sources of this compilation from, as {@code @shop/library}, in
     * place of their path below the source directory: {@code shop/items.ts} is {@code @shop/library/shop/items}, and
     * {@code index.ts} is {@code @shop/library}.
     *
     * @param name The name, as npm names a package
     * @return This compilation
     */
    public TypeScriptCompile name(String name) {
        if (!PACKAGE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Not the name of a package: " + name);
        }
        this.name = name;
        return this;
    }

    /**
     * Says that the tests of these sources are sources of their own, compiled apart and against these. A test file
     * among these, one whose name ends in {@code .test.ts} or {@code .spec.ts}, is then left out of the compilation:
     * nothing of it is in the output, and a warning names it and the directory it belongs in. Without this a test
     * file is compiled with the sources it is among.
     *
     * @param directory The directory of the tests, which the warning names
     * @return This compilation
     */
    public TypeScriptCompile testsIn(Path directory) {
        this.testsIn = directory;
        return this;
    }

    /**
     * Names the Java sources of what is on the class path, so that the declarations of the Java API have the
     * documentation of its types and methods, which an editor shows.
     *
     * @param sources Jars of sources, as a library publishes them beside its classes, and directories of sources
     * @return This compilation
     */
    public TypeScriptCompile documentation(List<Path> sources) {
        this.documentation = List.copyOf(sources);
        return this;
    }

    /**
     * Has the compilations of a session share the process of the TypeScript compiler, which otherwise each
     * compilation starts and ends, and the declarations of the Java API, which otherwise each compilation writes.
     * What runs many compilations in one JVM, as a development mode does for every edit, keeps a session and closes
     * it when it is done.
     *
     * @param session The session, which is used by one thread at a time
     * @return This compilation
     */
    public TypeScriptCompile session(Session session) {
        this.session = session;
        return this;
    }

    /**
     * Has the compilation keep its output, and compile the sources that changed since it last ran: those, the
     * sources that import one whose declarations changed, and those whose Java types name a type of one. The output
     * directory is then this compilation's alone, since it removes from it what it wrote before and no longer
     * writes. It keeps a record in the work directory, and compiles every source where the record is missing or
     * the class path, the compiler or an option is not what the record was written with.
     *
     * @param incremental Whether to compile what changed
     * @return This compilation
     */
    public TypeScriptCompile incremental(boolean incremental) {
        this.incremental = incremental;
        return this;
    }

    /**
     * Has each module carry its source map, for a debugger: a debugger that attaches to the application then shows
     * the TypeScript sources, by the files they were compiled from, and stops where a breakpoint is set in one. The
     * modules are larger by their maps, which name the files of the machine that compiled them: it is for a run
     * that is debugged, and not for what is shipped.
     *
     * @param sourceMaps Whether the modules carry their source maps
     * @return This compilation
     */
    public TypeScriptCompile sourceMaps(boolean sourceMaps) {
        this.sourceMaps = sourceMaps;
        return this;
    }

    // The address of a source for a debugger: the file of the first source directory that has the path
    private @Nullable String sourceAddress(String path) {
        for (Path directory : sourceDirectories) {
            Path file = directory.resolve(path);
            if (Files.isRegularFile(file)) {
                return file.toUri().toString();
            }
        }
        return null;
    }

    /**
     * Runs a compilation from the command line. The arguments are {@code --tsc}, {@code --sources},
     * {@code --classpath}, {@code --output} and {@code --work}, each followed by its value, lists in the form of a
     * class path. {@code --node-modules} takes the directory of the npm packages of the project. {@code --packages} takes
     * the prefixes of the Java packages to declare, separated by commas, beside the packages the sources import, which are
     * declared whether named or not. Of other packages the types that the API of those names are declared.
     * {@code --name} takes the name of the package other sources import these from. {@code --tests-in} takes the
     * directory of the tests of the sources, as {@link #testsIn} says. {@code --documentation} takes the jars and
     * directories of the Java sources the declarations are documented from, as {@link #documentation} says.
     * {@code --incremental true} keeps the output and compiles the sources that changed, as {@link #incremental} says.
     * {@code --source-maps true} has each module carry its source map, as {@link #sourceMaps} says. An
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

        TypeScriptCompile compile = new TypeScriptCompile(
            Path.of(required(named, "tsc")),
            paths(required(named, "sources")),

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
        if (named.containsKey("name")) {
            compile.name(named.get("name"));
        }
        if (named.containsKey("tests-in")) {
            compile.testsIn(Path.of(named.get("tests-in")));
        }
        if (named.containsKey("documentation")) {
            compile.documentation(paths(named.get("documentation")));
        }
        compile.incremental(Boolean.parseBoolean(named.get("incremental")));
        compile.sourceMaps(Boolean.parseBoolean(named.get("source-maps")));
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
        return run((Consumer<String>) messages::println);
    }

    /**
     * Compiles the sources.
     *
     * @param messages Receives the errors and warnings, each as one text that may have several lines. An error of
     *     the TypeScript compiler starts with the file and the place, as {@code /project/src/app/books.ts(3,5): },
     *     and what the Java compiler and the processors report with {@code error: } or {@code warning: }, where a
     *     processor names a source and its line as {@code app/books.ts:3: }.
     * @return Whether the sources compiled
     */
    public boolean run(Consumer<String> messages) {
        compiledSources = List.of();
        changes = null;
        try {
            Map<String, String> sources = sources(sourceDirectories);
            leaveOutTests(sources, messages);
            Path packages = nodeModules;
            if (packages == null) {
                // a test file written against Vitest imports the package, which the compiler has nowhere to find
                List<String> tests = sources.keySet().stream().filter(TypeScriptCompile::isVitestFile).toList();
                if (!tests.isEmpty()) {
                    messages.accept("warning: " + tests.size() + " test file(s) written against Vitest are not compiled, since no node_modules directory is named: " + tests);
                    sources.keySet().removeAll(tests);
                }
            }
            if (sources.isEmpty()) {
                if (incremental) {
                    TypeScriptIncrementalCompile.forget(output, work);
                }
                return true;
            }
            // the sources that were compiled before: what is kept of them beside the classes of the class path
            List<String> warnings = new ArrayList<>();
            Library before = compiledBefore(classpath, warnings);
            warnings.forEach(warning -> messages.accept("warning: " + warning));
            Map<String, String> library = before.declarations();
            // a source of the same path as one that was kept is the one being compiled
            for (String path : sources.keySet()) {
                for (String kept : List.of(path, TypeScriptCompiler.declarationPath(path))) {
                    library.remove(kept);
                    before.model().remove(kept);
                }
            }
            Path project = Files.createDirectories(work).toRealPath();
            Session kept = session;
            // the configuration of the project is the one this release writes, which a compiler that is kept has read.
            // It is written again as the compiler starts, and not before: a run that finds nothing to compile starts none
            // and leaves the configuration there
            boolean configured = kept != null && kept.serves(tsc, project, before.names());
            // the compiler looks for a package in the node_modules directory of the project it compiles
            link(project.resolve("node_modules"), packages == null ? null : packages.toRealPath());
            Path declarations = project.resolve(".micronaut/types");
            // sources that import nothing from Java have no declarations of Java, and the directory is still included
            Files.createDirectories(declarations);
            if (packages == null || !Files.isDirectory(packages.resolve("vitest"))) {
                Files.deleteIfExists(declarations.resolve("micronaut-test.d.ts"));
            }
            List<String> texts = new ArrayList<>(sources.values());
            texts.addAll(library.values());
            Map<String, JavaApiTypings.FunctionType> functionTypes = declareJavaApi(project, texts);
            // and what the run time has of Node.js, unless the project has declarations of Node.js of its own
            NodeTypings.writeTo(declarations, packages);
            if (packages != null && Files.isDirectory(packages.resolve("vitest"))) {
                JavaApiTypings.writeTestModule(declarations);
                String version = vitestVersion(packages.resolve("vitest"));
                if (version != null && !version.startsWith(VITEST_MAJOR + ".")) {
                    messages.accept("warning: the test files are run with Vitest " + version + ", and the run time is written for version " + VITEST_MAJOR
                        + ": it uses two internals of Vitest, its runner and the state of a worker, which another version may have changed");
                }
            }
            // what an editor is given to check the sources as this compilation does, before it may fail
            TypeScriptCompiler.writeEditorConfiguration(project, sourceDirectories, library, before.names());
            TypeScriptCompiler.Result compiled;
            // The compiler is a process, which a run that finds nothing to compile has no use for: it is started
            // when the first source is handed to it
            TypeScriptCompiler[] started = new TypeScriptCompiler[1];
            Supplier<TypeScriptCompiler> compiler = () -> {
                if (started[0] == null) {
                    if (!configured) {
                        try {
                            Files.deleteIfExists(project.resolve("tsconfig.json"));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                    started[0] = kept == null ? TypeScriptCompiler.start(tsc, project, before.names()) : kept.compiler(tsc, project, before.names());
                    // a compiler that is kept for a session serves a compilation that asks otherwise as well
                    started[0].sourceMaps(sourceMaps ? this::sourceAddress : null);
                }
                return started[0];
            };
            try {
                if (incremental) {
                    return new TypeScriptIncrementalCompile(this, sources, before, project, functionTypes, compiler, messages).run();
                }
                compiled = compiler.get().compile(sources, library, before.model());
            } catch (TypeScriptCompilationException e) {
                e.getErrors().forEach(error -> messages.accept(located(error, project, sourceDirectories)));
                return false;
            } finally {
                if (kept == null && started[0] != null) {
                    started[0].close();
                }
            }
            if (process(compiled, functionTypes, messages, output, classpath, null) == null) {
                return false;
            }
            compiledSources = List.copyOf(sources.keySet());
            keep(sources, compiled, project);
            return true;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @return The sources the last run compiled, by their path below the source directory: all of them, or where the
     *     compilation is {@linkplain #incremental incremental} those that changed and those that depend on what changed
     */
    public List<String> getCompiledSources() {
        return compiledSources;
    }

    /**
     * @return The files of the output the last run wrote and removed, where it is {@linkplain #incremental incremental}
     *     and compiled some of the sources: what copies the output elsewhere has no other file to look at. Null where
     *     any file may be another, as after a compilation of every source.
     */
    public @Nullable Changes getOutputChanges() {
        return changes;
    }

    void compiled(Collection<String> paths, @Nullable Changes changed) {
        compiledSources = List.copyOf(paths);
        changes = changed;
    }

    Path output() {
        return output;
    }

    Path work() {
        return work;
    }

    List<Path> classpath() {
        return classpath;
    }

    List<Path> sourceDirectories() {
        return sourceDirectories;
    }

    @Nullable String name() {
        return name;
    }

    @Nullable Session session() {
        return session;
    }

    // What the output depends on beside the sources: the compiler, the class path as the declarations of the Java
    // API were written from it, the options and the directories
    String configuration() {
        return tsc + "\n" + declared + "\n" + options + "\n" + packages + "\n" + name + "\n" + nodeModules + " " + installed(nodeModules) + "\n" + sourceDirectories + "\n" + tools()
            + (sourceMaps ? "\nwith source maps" : "");
    }

    // Makes the node_modules directory of the project the one that was named, or removes it where none is. A link
    // that leads there already is left as it is: an editor that watches the project sees nothing happen. Windows
    // lets an administrator or a developer mode alone create a symbolic link, and anybody a junction.
    private static void link(Path link, @Nullable Path target) throws IOException {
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

    /**
     * What tells one installation of npm packages from another: the file its package manager keeps in the directory,
     * by its size and time, and the description of every package of the directory, by its size and time too. A
     * package that is another version has another description, whoever installed it.
     *
     * @param nodeModules The {@code node_modules} directory, or null
     * @return What the directory has installed, as a text that is the same for as long as it has the same
     */
    public static String installed(@Nullable Path nodeModules) {
        if (nodeModules == null || !Files.isDirectory(nodeModules)) {
            return "";
        }
        StringBuilder installed = new StringBuilder();
        for (String kept : INSTALLATIONS) {
            stamp(nodeModules.resolve(kept), kept, installed);
        }
        try {
            for (Path entry : listed(nodeModules)) {
                String name = entry.getFileName().toString();
                if (name.startsWith("@")) {
                    // the packages of a scope
                    for (Path scoped : listed(entry)) {
                        stamp(scoped.resolve("package.json"), name + "/" + scoped.getFileName(), installed);
                    }
                } else if (!name.startsWith(".")) {
                    stamp(entry.resolve("package.json"), name, installed);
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

    // A file by its size and time, where it is one
    private static void stamp(Path file, String name, StringBuilder stamps) {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (attributes.isRegularFile()) {
                stamps.append(name).append(' ').append(attributes.size()).append(' ').append(attributes.lastModifiedTime().toMillis()).append('\n');
            }
        } catch (IOException | RuntimeException e) {
            // no such file: nothing to tell an installation by
        }
    }

    // What compiles the sources: the jars of the class path of the JVM, each by its size and time, and what the
    // processors and the visitors are loaded from, wherever that is. A build runs the tool with the compiler and
    // the processors on the class path of the JVM, a development mode loads them as it sees fit, and a build of
    // several projects has them in directories of classes: another release of any of them writes another output.
    // And the JDK the tool runs on, by its version: the declarations of the types of the JDK are written from its
    // classes, so those another JDK wrote are not the ones this one would write.
    static String tools() {
        StringBuilder tools = new StringBuilder();
        tools.append("jdk ").append(Runtime.version()).append(' ').append(System.getProperty("java.vendor", "")).append('\n');
        Set<Path> stamped = new HashSet<>();
        for (String entry : entries(System.getProperty("java.class.path", ""), File.pathSeparator)) {
            try {
                Path file = Path.of(entry).toAbsolutePath().normalize();
                if (Files.isRegularFile(file) && stamped.add(file)) {
                    stamp(file, entry, tools);
                }
            } catch (RuntimeException e) {
                tools.append(entry).append('\n');
            }
        }
        for (Path container : containers(TypeScriptCompile.class.getClassLoader())) {
            if (stamped.add(container)) {
                tools.append(stamp(container));
            }
        }
        return tools.toString();
    }

    /**
     * @param loader What loads the processors and the visitors
     * @return The jars and the directories it loads them from, and the one this tool is loaded from
     */
    static Set<Path> containers(@Nullable ClassLoader loader) {
        Set<Path> containers = new TreeSet<>();
        try {
            CodeSource source = TypeScriptCompile.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null && "file".equals(source.getLocation().getProtocol())) {
                containers.add(Path.of(source.getLocation().toURI()).toAbsolutePath().normalize());
            }
            if (loader != null) {
                for (String service : SERVICES) {
                    for (URL found : Collections.list(loader.getResources(service))) {
                        Path container = container(found, service);
                        if (container != null) {
                            containers.add(container);
                        }
                    }
                }
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            // what cannot be asked is not told apart
        }
        return containers;
    }

    // The jar or the directory a resource is in, or null where it is in neither
    private static @Nullable Path container(URL resource, String name) throws URISyntaxException {
        String address = resource.toString();
        if (address.startsWith("jar:file:")) {
            int end = address.indexOf("!/");
            return end < 0 ? null : Path.of(new URI(address.substring("jar:".length(), end))).toAbsolutePath().normalize();
        }
        if (!address.startsWith("file:")) {
            return null;
        }
        Path file = Path.of(resource.toURI()).toAbsolutePath().normalize();
        for (int i = name.split("/").length; i > 0 && file != null; i--) {
            file = file.getParent();
        }
        return file;
    }

    /**
     * @param container A jar or a directory of classes
     * @return What tells it from another release of itself: the size and time of the jar, or of every file of the
     *     directory
     */
    static String stamp(Path container) {
        StringBuilder stamps = new StringBuilder();
        if (Files.isDirectory(container)) {
            try (Stream<Path> files = Files.walk(container)) {
                for (Path file : files.sorted().toList()) {
                    stamp(file, file.toString(), stamps);
                }
            } catch (IOException | RuntimeException e) {
                stamps.append(container).append(' ').append(e).append('\n');
            }
        } else {
            stamp(container, container.toString(), stamps);
        }
        return stamps.toString();
    }

    // Keeps beside the classes what a later compilation needs of the sources: the declarations the compiler wrote
    // for each, which say nothing of what is private to it, and the model. A test file is no part of what others
    // import from.
    private void keep(Map<String, String> sources, TypeScriptCompiler.Result compiled, Path project) throws IOException {
        Path sourceRoot = project.resolve(TypeScriptCompiler.SOURCE_DIRECTORY);
        Map<String, TypeScriptModel.Module> model = new LinkedHashMap<>();
        for (TypeScriptModel.Module module : compiled.modules()) {
            String path = sourceRoot.relativize(Path.of(module.fileName())).toString().replace(File.separatorChar, '/');
            String source = sources.get(path);
            if (source == null || isVitestFile(path)) {
                continue;
            }
            // a source for which the compiler wrote none is kept as it is: one that holds nothing but declarations
            String declarations = compiled.declarations().get(path);
            Path kept = output.resolve(DECLARATIONS + (declarations == null ? path : TypeScriptCompiler.declarationPath(path)));
            Files.createDirectories(kept.getParent());
            Files.writeString(kept, declarations == null ? source : declarations);
            model.put(path, module);
        }
        Path file = output.resolve(MODEL);
        Files.createDirectories(file.getParent());
        Files.writeString(file, TypeScriptModelFile.write(model));
        if (name != null) {
            Files.writeString(output.resolve(NAME), name);
            // where the run time finds the module behind each name
            StringBuilder imports = new StringBuilder();
            names(name, compiled.declarations().keySet()).forEach((imported, path) -> imports.append(imported).append(" /").append(path).append(".js\n"));
            Files.writeString(output.resolve(NpmPackages.IMPORTS), imports);
        }
    }

    // The names the sources of a library are imported by, each with the path of the source without its ending
    static Map<String, String> names(String library, Collection<String> paths) {
        Map<String, String> names = new LinkedHashMap<>();
        for (String path : paths) {
            if (isVitestFile(path)) {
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
    static Library compiledBefore(List<Path> classpath, List<String> warnings) throws IOException {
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
            unlike.forEach((first, names) -> warnings.add(first.getFileName() + " and " + entry.getFileName() + " both have the Java type " + names.get(0)
                + (names.size() > 1 ? " and " + (names.size() - 1) + " more" : "") + ", and not the same: the one of " + first.getFileName()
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
            different.forEach((first, paths) -> warnings.add(first.getFileName() + " and " + entry.getFileName() + " both have the TypeScript declarations "
                + paths.get(0) + (paths.size() > 1 ? " and " + (paths.size() - 1) + " more" : "") + ", and not the same: those of " + first.getFileName()
                + " are read, which is first on the class path"));
        }
        return new Library(found, model, packageNames);
    }

    // What one entry of a class path keeps: a directory of classes, or a jar
    private static Kept kept(Path entry) throws IOException {
        if (Files.isDirectory(entry)) {
            Path kept = entry.resolve(DECLARATIONS);
            if (!Files.isDirectory(kept)) {
                return Kept.NONE;
            }
            Path model = entry.resolve(MODEL);
            List<JavaType> javaTypes = new ArrayList<>();
            try (Stream<Path> files = Files.walk(entry)) {
                for (Path file : files.filter(candidate -> candidate.toString().endsWith(".class")).sorted().toList()) {
                    String name = entry.relativize(file).toString().replace(File.separatorChar, '/');
                    if (!name.startsWith("META-INF/")) {
                        CRC32 checksum = new CRC32();
                        checksum.update(Files.readAllBytes(file));
                        javaTypes.add(new JavaType(name.substring(0, name.length() - ".class".length()).replace('/', '.'), entry, checksum.getValue()));
                    }
                }
            }
            Path named = entry.resolve(NAME);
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
            if (jar.getEntry(MODEL) == null && jar.stream().noneMatch(candidate -> candidate.getName().startsWith(DECLARATIONS))) {
                return Kept.NONE;
            }
            for (ZipEntry file : jar.stream().filter(candidate -> candidate.getName().endsWith(".class") && !candidate.getName().startsWith("META-INF/")).toList()) {
                String name = file.getName();
                javaTypes.add(new JavaType(name.substring(0, name.length() - ".class".length()).replace('/', '.'), entry, file.getCrc()));
            }
            for (ZipEntry file : jar.stream().filter(candidate -> !candidate.isDirectory() && candidate.getName().startsWith(DECLARATIONS)
                && candidate.getName().endsWith(".ts")).sorted(Comparator.comparing(ZipEntry::getName)).toList()) {
                try (InputStream stream = jar.getInputStream(file)) {
                    declarations.put(file.getName().substring(DECLARATIONS.length()), new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            ZipEntry kept = jar.getEntry(MODEL);
            if (kept != null) {
                try (InputStream stream = jar.getInputStream(kept)) {
                    model = TypeScriptModelFile.read(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            ZipEntry named = jar.getEntry(NAME);
            if (named != null) {
                try (InputStream stream = jar.getInputStream(named)) {
                    libraryName = new String(stream.readAllBytes(), StandardCharsets.UTF_8).strip();
                }
            }
        }
        return new Kept(declarations, model, javaTypes, libraryName);
    }

    // Takes the test files out of sources whose tests are sources of their own, and says which. A session, which
    // compiles on every edit, is told once and again when the files are others.
    private void leaveOutTests(Map<String, String> sources, Consumer<String> messages) {
        if (testsIn == null) {
            return;
        }
        List<String> tests = sources.keySet().stream().filter(TypeScriptCompile::isVitestFile).toList();
        sources.keySet().removeAll(tests);
        String warning = "";
        if (!tests.isEmpty()) {
            List<Path> files = tests.stream().map(path -> sourceDirectories.stream().map(directory -> directory.resolve(path))
                .filter(Files::isRegularFile).findFirst().orElse(Path.of(path))).toList();
            warning = tests.size() + " test file(s) among the sources are not compiled, since the tests of these sources are in " + testsIn + ": " + files;
        }
        if ((session == null || session.tells(work, warning)) && !warning.isEmpty()) {
            messages.accept("warning: " + warning);
        }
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
                    // of two directories with a source of the same path, the first has it, as a message names it
                    sources.putIfAbsent(directory.relativize(file).toString().replace(File.separatorChar, '/'), Files.readString(file));
                }
            }
        }
        return sources;
    }

    /**
     * @param vitest The directory of the package
     * @return Its version, or null where its description says none
     * @throws IOException If the description cannot be read
     */
    static @Nullable String vitestVersion(Path vitest) throws IOException {
        Path description = vitest.resolve("package.json");
        if (!Files.isRegularFile(description)) {
            return null;
        }
        // read without a JSON mapper, which need not be on the class path of the compilation. A package
        // as npm installs it has its version at the top
        Matcher matcher = VERSION.matcher(Files.readString(description));
        return matcher.find() ? matcher.group(1) : null;
    }

    // Writes the declarations of the Java types TypeScript can import, where the configuration of the project
    // includes them
    private Map<String, JavaApiTypings.FunctionType> declareJavaApi(Path project, Collection<String> sources) throws IOException {
        // of the JDK, the types the sources import and a few that every application meets
        Map<String, byte[]> jdkTypes = JavaApiTypings.jdkTypes(sources, JDK_CLASSES);
        List<byte[]> jdk = List.copyOf(jdkTypes.values());
        // a prefix selects the package it names and the ones below it, and a package a source imports is selected
        // whether it is named or not (BL28)
        Set<String> imported = JavaApiTypings.importedPackages(sources);
        Predicate<String> selected = name -> imported.contains(name)
            || packages.stream().anyMatch(prefix -> (name + ".").startsWith(prefix.endsWith(".") ? prefix : prefix + "."));
        List<Path> present = classpath.stream().filter(Files::exists).toList();
        Path directory = project.resolve(".micronaut/types");
        // Reading the class path takes longer than the rest of a compilation. The compilations of a session read it
        // once for as long as it stays the same, and the sources import the same packages and types of the JDK.
        Session kept = session;
        String read = kept == null && !incremental ? "" : declaredFrom(present, imported, jdkTypes.keySet());
        declared = read;
        if (kept != null && Files.isRegularFile(directory.resolve("micronaut.d.ts"))) {
            Map<String, JavaApiTypings.FunctionType> functions = kept.declared(project, read);
            if (functions != null) {
                return functions;
            }
        }
        // A JVM that compiles once, as a command of a build tool does, has no session: the declarations another
        // JVM wrote from the same class path, with the same tool, are the ones it would write
        String written = read.isEmpty() ? "" : digest(read + "\n" + tools());
        Map<String, JavaApiTypings.FunctionType> before = written.isEmpty() ? null : declaredBefore(directory, written);
        if (before != null) {
            if (kept != null) {
                kept.declared(project, read, before);
            }
            return before;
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
        return declared.functions();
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
    private String declaredFrom(List<Path> present, Set<String> imported, Set<String> jdkTypes) throws IOException {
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
                    for (Path file : files.filter(candidate -> candidate.toString().endsWith(".class")).sorted().toList()) {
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

    // Runs the Java compiler on nothing but a source to start on, with the processors of the class path and the one
    // that writes the Java types of the TypeScript sources
    // The outcome is null where the sources did not compile. Where some of the sources are compiled, the processor
    // is told of all of them.
    TypeScriptIncrement.@Nullable Outcome process(TypeScriptCompiler.Result compiled, Map<String, JavaApiTypings.FunctionType> functionTypes, Consumer<String> messages,
                                                  Path into, List<Path> against, @Nullable TypeScriptIncrement increment) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            messages.accept("The TypeScript sources are compiled with the Java compiler, which this Java runtime does not have");
            return null;
        }
        Files.createDirectories(into);
        // the Java sources of the generated types are kept beside the other work, out of what is packaged
        Path generated = Files.createDirectories(work.resolve("java"));
        List<Processor> processors = new ArrayList<>();
        TypeScriptBeanDefinitionProcessor processor = new TypeScriptBeanDefinitionProcessor(compiled, null).functionTypes(functionTypes).output(into);
        if (increment == null || !increment.modulesOnly()) {
            // those of Micronaut's annotation processing write their class files to the output themselves, see DirectOutput
            Set<Path> created = new HashSet<>();
            ServiceLoader.load(Processor.class, TypeScriptCompile.class.getClassLoader()).stream()
                .forEach(found -> processors.add(DirectOutput.of(found.get(), found.type().getName(), into, created)));
        }
        if (increment != null) {
            processor.increment(increment);
        }
        processors.add(processor);
        List<String> arguments = new ArrayList<>(List.of("-d", into.toString(), "-s", generated.toString(), "-parameters"));
        if (!against.isEmpty()) {
            arguments.add("-classpath");
            arguments.add(String.join(File.pathSeparator, against.stream().map(Path::toString).toList()));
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
            // A warning is said where a processor reports it: about the sources, which their author can change.
            // What the Java compiler itself warns of is about the Java types the build writes, and is not said.
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR || diagnostic.getKind() == Diagnostic.Kind.MANDATORY_WARNING
                || diagnostic.getKind() == Diagnostic.Kind.WARNING && PROCESSOR_WARNING.equals(diagnostic.getCode())) {
                messages.accept(diagnostic.getKind().name().toLowerCase(Locale.ENGLISH) + ": " + diagnostic.getMessage(Locale.ENGLISH));
            }
        }
        // the class of the source the compiler started on is not part of what was compiled
        Path trigger = into.resolve(TRIGGER_PACKAGE);
        Files.deleteIfExists(trigger.resolve(TRIGGER + ".class"));
        try (Stream<Path> left = Files.isDirectory(trigger) ? Files.list(trigger) : Stream.empty()) {
            if (left.findAny().isEmpty()) {
                Files.deleteIfExists(trigger);
            }
        }
        return compiledJava ? processor.getOutcome() : null;
    }

    /**
     * A message of the compiler names a source by its path in the project of the work directory, where the sources
     * are copied: relative to the project, or absolute. A reader and an editor want the file of the source directory
     * it was copied from, so that is what the message names where one of the directories has it (BL38).
     *
     * @param message The message
     * @param project The project in the work directory
     * @param sourceDirectories The directories of the sources
     * @return The message, naming the file of a source directory
     */
    static String located(String message, Path project, List<Path> sourceDirectories) {
        Path sourceRoot = project.resolve(TypeScriptCompiler.SOURCE_DIRECTORY);
        // the compiler names a file with slashes, and a message of the build with the separator of the system
        String slashed = sourceRoot.toString().replace(File.separatorChar, '/') + "/";
        for (String prefix : List.of(sourceRoot + File.separator, slashed, TypeScriptCompiler.SOURCE_DIRECTORY + "/")) {
            if (!message.startsWith(prefix)) {
                continue;
            }
            int end = prefix.length();
            while (end < message.length() && message.charAt(end) != '(' && message.charAt(end) != ':') {
                end++;
            }
            String relative = message.substring(prefix.length(), end);
            for (Path directory : sourceDirectories) {
                Path file = directory.resolve(relative);
                if (Files.isRegularFile(file)) {
                    return file.toAbsolutePath().normalize() + message.substring(end);
                }
            }
        }
        return message;
    }

    static boolean isVitestFile(String path) {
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

    /**
     * What a run changed in the output.
     *
     * @param written The files it wrote, by their path below the output: some of them with what they held before
     * @param removed The files it removed
     */
    public record Changes(Set<String> written, Set<String> removed) {

        /**
         * @param written The files it wrote
         * @param removed The files it removed
         */
        public Changes {
            written = Set.copyOf(written);
            removed = Set.copyOf(removed);
        }
    }

    /**
     * What a class path keeps of the sources that were compiled before.
     *
     * @param declarations The declarations by the path they are imported by
     * @param model The model of the source of each, by the same path
     * @param names The path of a source without its ending, by the name of a package it is imported by
     */
    record Library(Map<String, String> declarations, Map<String, TypeScriptModel.Module> model, Map<String, String> names) {
    }

    /**
     * The compilations of one JVM that share the process of the TypeScript compiler: one process for each project
     * directory, which serves every compilation of that directory until the session is closed. Each compilation
     * sends the sources it compiles, so the process keeps nothing that a later compilation would read out of date.
     * The declarations of the Java API of a project directory are kept too, and written again where the class path
     * changed or the sources import other packages or other types of the JDK.
     */
    public static final class Session implements AutoCloseable {

        private final Map<Path, Running> compilers = new LinkedHashMap<>();
        private final Map<Path, Declared> declarations = new LinkedHashMap<>();
        // what a compilation that keeps its output read of its record, by its work directory
        private final Map<Path, Object> records = new LinkedHashMap<>();
        // what the compilations that keep to a work directory were last warned of that they say on every run
        private final Map<Path, String> warned = new LinkedHashMap<>();

        // Whether the compiler kept for a project was started for this executable and these names, which the
        // configuration of the project is written for
        synchronized boolean serves(Path tsc, Path project, Map<String, String> names) {
            Running running = compilers.get(project);
            return running != null && running.tsc().equals(tsc) && running.names().equals(names);
        }

        synchronized TypeScriptCompiler compiler(Path tsc, Path project, Map<String, String> names) {
            Running running = compilers.get(project);
            if (running != null && serves(tsc, project, names)) {
                return running.compiler();
            }
            if (running != null) {
                compilers.remove(project);
                running.compiler().close();
            }
            TypeScriptCompiler started = TypeScriptCompiler.start(tsc, project, names);
            compilers.put(project, new Running(tsc, Map.copyOf(names), started));
            return started;
        }

        // The functional interfaces the declarations of the Java API of a project offer a function for, where the
        // declarations were written from what the digest stands for; null where they were written from anything else
        synchronized @Nullable Map<String, JavaApiTypings.FunctionType> declared(Path project, String read) {
            Declared declared = declarations.get(project);
            return declared != null && declared.read().equals(read) ? declared.functions() : null;
        }

        synchronized void declared(Path project, String read, Map<String, JavaApiTypings.FunctionType> functions) {
            declarations.put(project, new Declared(read, functions));
        }

        // Whether the compilations of a work directory were not told this by the last of them
        synchronized boolean tells(Path work, String warning) {
            return !warning.equals(warned.put(work, warning));
        }

        synchronized @Nullable Object record(Path work) {
            return records.get(work);
        }

        synchronized void record(Path work, Object read) {
            records.put(work, read);
        }

        /**
         * Ends the processes of the compiler.
         */
        @Override
        public synchronized void close() {
            records.clear();
            warned.clear();
            compilers.values().forEach(running -> running.compiler().close());
            compilers.clear();
            declarations.clear();
        }

        private record Running(Path tsc, Map<String, String> names, TypeScriptCompiler compiler) {
        }

        private record Declared(String read, Map<String, JavaApiTypings.FunctionType> functions) {
        }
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
