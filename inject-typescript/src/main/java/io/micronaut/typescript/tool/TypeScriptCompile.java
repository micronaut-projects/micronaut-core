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
import io.micronaut.typescript.processing.TypeScriptIncrement;
import io.micronaut.typescript.typings.JavaApiTypings;
import io.micronaut.typescript.typings.NodeTypings;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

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
 *
 * @since 5.4.0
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
    static final String LIBRARY_NAME = "META-INF/micronaut/typescript/library.name";

    static final String WARNING_PREFIX = "warning: ";
    private static final String VITEST = "vitest";
    // the version of Vitest whose internals the run time uses
    private static final String VITEST_MAJOR = "5";
    private static final Pattern PACKAGE_NAME = Pattern.compile("(?:@[a-z0-9][\\w.-]*/)?[a-z0-9][\\w.-]*");

    private final Path tsc;
    private final List<Path> sourceDirectories;
    private final List<Path> classpath;
    private final Path output;
    private final Path work;
    private final List<String> packages;
    private final List<String> options;
    private @Nullable Path nodeModules;
    // the names the modules of the sources and of the libraries are imported by
    private final Set<String> known = new HashSet<>();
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
        TypeScriptCompile compile = TypeScriptCompileArgs.parse(args).toCompile();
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
        return run(messages::println);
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
            Map<String, String> sources = TypeScriptLibraryReader.sources(sourceDirectories);
            leaveOutTests(sources, messages);
            Path npmModules = nodeModules;
            if (npmModules == null) {
                // a test file written against Vitest imports the package, which the compiler has nowhere to find
                List<String> tests = sources.keySet().stream().filter(TypeScriptCompile::isVitestFile).toList();
                if (!tests.isEmpty()) {
                    messages.accept(WARNING_PREFIX + tests.size() + " test file(s) written against Vitest are not compiled, since no node_modules directory is named: " + tests);
                    tests.forEach(sources::remove);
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
            warnings.forEach(warning -> messages.accept(WARNING_PREFIX + warning));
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
            known.clear();
            known.addAll(before.names().keySet());
            if (name != null) {
                known.add(name);
            }
            boolean configured = kept != null && kept.serves(tsc, project, before.names());
            // the compiler looks for a package in the node_modules directory of the project it compiles
            TypeScriptLibraryReader.link(project.resolve("node_modules"), npmModules == null ? null : npmModules.toRealPath());
            Path declarations = project.resolve(".micronaut/types");
            // sources that import nothing from Java have no declarations of Java, and the directory is still included
            Files.createDirectories(declarations);
            if (npmModules == null || !Files.isDirectory(npmModules.resolve(VITEST))) {
                Files.deleteIfExists(declarations.resolve("micronaut-test.d.ts"));
            }
            List<String> texts = new ArrayList<>(sources.values());
            texts.addAll(library.values());
            TypeScriptLibraryReader.DeclaredApi api = TypeScriptLibraryReader.declareJavaApi(project, texts, classpath, packages, documentation, kept, incremental);
            declared = api.digest();
            Map<String, JavaApiTypings.FunctionType> functionTypes = api.functions();
            // and what the run time has of Node.js, unless the project has declarations of Node.js of its own
            NodeTypings.writeTo(declarations, npmModules);
            if (npmModules != null && Files.isDirectory(npmModules.resolve(VITEST))) {
                JavaApiTypings.writeTestModule(declarations);
                String version = vitestVersion(npmModules.resolve(VITEST));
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
            @Nullable TypeScriptCompiler[] started = new TypeScriptCompiler[1];
            Supplier<TypeScriptCompiler> compiler = () -> {
                TypeScriptCompiler running = started[0];
                if (running == null) {
                    if (!configured) {
                        try {
                            Files.deleteIfExists(project.resolve("tsconfig.json"));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }
                    running = kept == null ? TypeScriptCompiler.start(tsc, project, before.names()) : kept.compiler(tsc, project, before.names());
                    started[0] = running;
                    // a compiler that is kept for a session serves a compilation that asks otherwise as well
                    running.sourceMaps(sourceMaps ? this::sourceAddress : null);
                }
                return running;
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
                TypeScriptCompiler running = started[0];
                if (kept == null && running != null) {
                    running.close();
                }
            }
            if (process(compiled, functionTypes, messages, output, classpath, null) == null) {
                return false;
            }
            compiledSources = List.copyOf(sources.keySet());
            TypeScriptLibraryReader.keep(sources, compiled, project, output, name);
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

    /**
     * What tells one installation of npm packages from another: the file its package manager keeps in the directory,
     * by its size and time, and the description of every package of the directory, by its size and time too. A
     * package that is another version has another description, whoever installed it.
     *
     * @param nodeModules The {@code node_modules} directory, or null
     * @return What the directory has installed, as a text that is the same for as long as it has the same
     */
    public static String installed(@Nullable Path nodeModules) {
        return TypeScriptLibraryReader.installed(nodeModules);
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

    TypeScriptIncrement.@Nullable Outcome process(TypeScriptCompiler.Result compiled, Map<String, JavaApiTypings.FunctionType> functionTypes, Consumer<String> messages,
                                                  Path into, List<Path> against, @Nullable TypeScriptIncrement increment) throws IOException {
        if (!new ApplicationImports(sourceDirectories, nodeModules, known, classpath).check(compiled.javaScript(), messages)) {
            return null;
        }
        return TypeScriptJavaCompiler.compile(compiled, functionTypes, options, work, messages, into, against, increment);
    }

    static List<String> junctionCommand(Path link, Path target) throws IOException {
        return TypeScriptLibraryReader.junctionCommand(link, target);
    }

    static String tools() {
        return TypeScriptJavaCompiler.tools();
    }

    static Set<Path> containers(@Nullable ClassLoader loader) {
        return TypeScriptJavaCompiler.containers(loader);
    }

    static String stamp(Path container) {
        return TypeScriptJavaCompiler.stamp(container);
    }

    static Map<String, String> names(String library, Collection<String> paths) {
        return TypeScriptLibraryReader.names(library, paths);
    }

    static Library compiledBefore(List<Path> classpath, List<String> warnings) throws IOException {
        return TypeScriptLibraryReader.compiledBefore(classpath, warnings);
    }

    static @Nullable String vitestVersion(Path vitest) throws IOException {
        return TypeScriptLibraryReader.vitestVersion(vitest);
    }

    static String digest(String text) {
        return TypeScriptLibraryReader.digest(text);
    }

    static String located(String message, Path project, List<Path> sourceDirectories) {
        return TypeScriptJavaCompiler.located(message, project, sourceDirectories);
    }

    static boolean isVitestFile(String path) {
        return path.endsWith(".test.ts") || path.endsWith(".spec.ts");
    }

    // Takes the test files out of sources whose tests are sources of their own, and says which. A session, which
    // compiles on every edit, is told once and again when the files are others.
    private void leaveOutTests(Map<String, String> sources, Consumer<String> messages) {
        if (testsIn == null) {
            return;
        }
        List<String> tests = sources.keySet().stream().filter(TypeScriptCompile::isVitestFile).toList();
        tests.forEach(sources::remove);
        String warning = "";
        if (!tests.isEmpty()) {
            List<Path> files = tests.stream().map(path -> sourceDirectories.stream().map(directory -> directory.resolve(path))
                .filter(Files::isRegularFile).findFirst().orElse(Path.of(path))).toList();
            warning = tests.size() + " test file(s) among the sources are not compiled, since the tests of these sources are in " + testsIn + ": " + files;
        }
        if ((session == null || session.tells(work, warning)) && !warning.isEmpty()) {
            messages.accept(WARNING_PREFIX + warning);
        }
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
     * directory, which serves every compilation of that directory until the session is closed, for the few project
     * directories compiled last: the process of the one compiled longest ago is ended where another needs one, as it
     * holds several hundred MB. Each compilation sends the sources it compiles, so the process keeps nothing that a
     * later compilation would read out of date.
     * The declarations of the Java API of a project directory are kept too, and written again where the class path
     * changed or the sources import other packages or other types of the JDK.
     */
    public static final class Session implements AutoCloseable {

        // how many processes of the compiler a session keeps: development mode compiles a project directory or two,
        // the main sources and the tests
        private static final int KEPT_COMPILERS = 4;

        // in the order they were last used, the one used longest ago first
        private final Map<Path, Running> compilers = new LinkedHashMap<>(16, 0.75f, true);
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
            while (compilers.size() >= KEPT_COMPILERS) {
                Iterator<Running> eldest = compilers.values().iterator();
                Running ended = eldest.next();
                eldest.remove();
                ended.compiler().close();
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
}
