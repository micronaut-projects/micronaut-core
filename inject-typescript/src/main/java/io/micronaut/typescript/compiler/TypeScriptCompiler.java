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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscApiException;
import io.micronaut.typescript.compiler.api.TscResponse;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import io.micronaut.typescript.compiler.api.TscSyntax;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Compiles TypeScript sources into Java sources for the Java compiler: the TypeScript compiler checks them, their
 * model is read from it, and a Java type is written for each TypeScript type.
 *
 * <p>The compiler works in a project directory that holds the configuration and the declarations of the Java API,
 * under {@code .micronaut/types}. The sources are given to each compilation and need not be files. One compiler
 * process serves every compilation, so a compiler is used by one thread at a time.</p>
 *
 * @since 5.4.0
 */
@Experimental
public final class TypeScriptCompiler implements AutoCloseable {

    /**
     * The directory of the project that Java packages start in.
     */
    public static final String SOURCE_DIRECTORY = "src";

    /**
     * The configuration an editor is given beside the work directory of a compilation, which a {@code tsconfig.json}
     * of a source directory extends: {@code { "extends": "../../../build/typescript/main/tsconfig.editor.json" }}.
     */
    public static final String EDITOR_CONFIGURATION = "tsconfig.editor.json";

    /**
     * Where the declarations of the sources compiled before are written for an editor, below the project directory.
     */
    public static final String LIBRARY_DIRECTORY = ".micronaut/library";

    /**
     * The system property that lets a compiler of another release than {@link TscApiClient#COMPILER_VERSION} be tried.
     */
    public static final String ANY_VERSION_PROPERTY = "micronaut.typescript.compiler.any-version";

    private static final String OUTPUT_DIRECTORY = "dist";
    // where the declarations of the Java API are, which the project includes
    private static final String TYPES_DIRECTORY = ".micronaut/types";

    // what the sources are checked with, for the build and for an editor alike
    private static final String LANGUAGE_OPTIONS = """
            "target": "es2023",
            "module": "esnext",
            "moduleResolution": "bundler",
            "strict": true,
            "experimentalDecorators": true,
        """;
    private static final String TSCONFIG = """
        {
          "compilerOptions": {
        """ + LANGUAGE_OPTIONS + """
            "rootDir": "src",
            "outDir": "dist",
            "sourceMap": true,
            "declaration": true,
            "types": []
          },
          "include": ["src", ".micronaut/types"]
        }
        """;
    private static final int CATEGORY_ERROR = 1;
    private static final String KEEP_CONTEXT = "micronaut.typescript.await-context";
    // What the build writes into the JavaScript it emits, beside what the compiler emits: a number that goes up when
    // that changes, so that what was emitted before is emitted again. 2: the functions that wait keep their context.
    // 3: a module imports the console of its own logger. 5: the declarations keep the
    // types of the functions that wait, and the catch clauses are found in the syntax tree of the source. 6: what a
    // function reads turn by turn is asked for its turns with the context of the function
    private static final int EMITTED_FORM = 6;
    // The errors of a name that has no value where it is used: one that only refers to a type (TS2693), and a
    // variable, a class or an enum used before its declaration (TS2448, TS2449, TS2450)
    private static final Set<Integer> NO_VALUE_YET = Set.of(2693, 2448, 2449, 2450);
    // the declaration of an alias, as a source and as the declarations of one write it: type Name = and type Name<T> =
    private static final Pattern ALIAS = Pattern.compile("\\btype\\s+[\\w$]+\\s*[<=]");
    // The functions of the run time that the copy of the sources the JavaScript is emitted from calls, and the console
    // a module imports, declared for that copy alone: the declarations the compiler writes from the copy say what a
    // function that waits returns, which an undeclared function would make any. The sources cannot call them.
    private static final String EMITTED_HELPERS_FILE = "micronaut-emitted.d.ts";
    private static final String EMITTED_HELPERS = "declare function " + ContextAwaits.VALUE + "<T>(value: T, ...ignored: unknown[]): T;\n"
        + "declare function " + ContextAwaits.CONTEXT + "(): unknown;\n"
        + "declare function " + ContextAwaits.RESUME + "(context: unknown): (() => undefined) | undefined;\n"
        + "declare function " + ContextAwaits.TURNS + "<T>(iterable: T, ...ignored: unknown[]): T;\n"
        + "declare function " + SinglePublisherAwaits.FUNCTION + "<T>(value: T): T;\n"
        + "declare function " + CatchClauses.FUNCTION + "<T>(caught: T): T;\n"
        + "declare module \"" + ModuleConsoles.SCHEME + "*\" {\n"
        + "    const console: typeof globalThis.console;\n"
        + "    export default console;\n"
        + "}\n";

    private static final String TSCONFIG_FILE = "tsconfig.json";
    private static final String DECLARATION_SUFFIX = ".d.ts";
    private static final String SNAPSHOT = "snapshot";
    private static final String FILES = "files";
    private static final String FILE_NAME = "fileName";

    // the release of each executable that was asked
    private static final Map<Path, String> VERSIONS = new ConcurrentHashMap<>();

    private final Path tsc;
    private final Path project;
    // gives the address of a source to a debugger, where the modules carry their source maps
    private final AtomicReference<@Nullable Function<String, @Nullable String>> sourceAddresses = new AtomicReference<>();
    private final TscSyntax syntax = TscSyntax.forVersion(TscApiClient.COMPILER_VERSION);
    // the process of the compiler, started again where it dies
    private TscApiClient client;
    // the snapshots the compilation in progress opened, which the server keeps until they are released
    private final List<Long> openSnapshots = new ArrayList<>();

    private TypeScriptCompiler(Path tsc, Path project) {
        this.tsc = tsc;
        this.project = project;
        checkVersion(tsc);
        this.client = TscApiClient.start(tsc, project);
    }

    // The protocol of the API server belongs to one release of the compiler: another release is refused here, with
    // its version, where it would otherwise fail in the middle of a compilation with a message about the protocol
    private static void checkVersion(Path tsc) {
        if (Boolean.getBoolean(ANY_VERSION_PROPERTY)) {
            return;
        }
        String version = VERSIONS.computeIfAbsent(tsc.toAbsolutePath().normalize(), TscApiClient::version);
        if (!version.equals(TscApiClient.COMPILER_VERSION)) {
            throw new TscApiException(null, "The TypeScript compiler at " + tsc + " is version " + version + ", and this version of Micronaut works with "
                + TscApiClient.COMPILER_VERSION + " alone: the protocol it drives the compiler by changes with each release. Install that release, or set the system property "
                + ANY_VERSION_PROPERTY + " to try another", null);
        }
    }

    /**
     * Writes the configuration an editor is given, so that it checks the sources as the build does: with the
     * declarations of the Java API, and with those of the sources compiled before, which a source imports by its
     * path as if they were beside it. It checks and writes nothing of its own, and as the build it reports the
     * errors of the sources and not those of the declarations.
     *
     * @param project The project directory of the compilation
     * @param sourceDirectories The directories of the sources
     * @param library The declarations of the sources compiled before, by their path below the source directory
     * @param names The path of a source compiled before, without its ending, by the name of a package it is imported by
     * @return The configuration that was written
     * @throws IOException If it cannot be written
     */
    public static Path writeEditorConfiguration(Path project, List<Path> sourceDirectories, Map<String, String> library, Map<String, String> names) throws IOException {
        // A file is written where it is another, and removed where the library has it no longer: an editor that
        // watches the directory is told of what changed, and of nothing after an edit that changed nothing here
        Path libraryDirectory = project.resolve(LIBRARY_DIRECTORY);
        Set<Path> kept = new HashSet<>();
        for (Map.Entry<String, String> entry : library.entrySet()) {
            Path file = libraryDirectory.resolve(entry.getKey()).normalize();
            kept.add(file);
            writeWhereItDiffers(file, entry.getValue());
        }
        if (Files.isDirectory(libraryDirectory)) {
            try (Stream<Path> files = Files.walk(libraryDirectory)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    if (Files.isDirectory(file)) {
                        try (Stream<Path> left = Files.list(file)) {
                            if (left.findAny().isPresent()) {
                                continue;
                            }
                        }
                        Files.delete(file);
                    } else if (!kept.contains(file.normalize())) {
                        Files.delete(file);
                    }
                }
            }
        }
        List<String> roots = new ArrayList<>();
        for (Path directory : sourceDirectories) {
            roots.add(jsonString(directory.toAbsolutePath().normalize().toString().replace(File.separatorChar, '/')));
        }
        List<String> rootDirs = new ArrayList<>(roots);
        rootDirs.add(jsonString("./" + LIBRARY_DIRECTORY));
        List<String> include = new ArrayList<>(roots);
        include.add(jsonString("./" + TYPES_DIRECTORY));
        include.add(jsonString("./" + LIBRARY_DIRECTORY));
        // the npm packages the build was named, which a source outside the project does not find by its directory
        List<String> named = new ArrayList<>(paths(names, LIBRARY_DIRECTORY));
        if (Files.exists(project.resolve("node_modules"))) {
            named.add("\"*\": [\"./node_modules/*\"]");
        }
        String paths = named.isEmpty() ? "" : "    \"paths\": { " + String.join(", ", named) + " },\n";
        String configuration = "{\n  \"compilerOptions\": {\n" + LANGUAGE_OPTIONS
            + paths
            + "    \"noEmit\": true,\n    \"skipLibCheck\": true,\n    \"types\": [],\n    \"rootDirs\": [" + String.join(", ", rootDirs) + "]\n  },\n"
            + "  \"include\": [" + String.join(", ", include) + "]\n}\n";
        Path file = project.resolve(EDITOR_CONFIGURATION);
        writeWhereItDiffers(file, configuration);
        return file;
    }

    /**
     * Writes a file, unless it has the text already: what watches the file is told of a change only.
     *
     * @param file The file
     * @param text Its text
     * @throws IOException If it cannot be read or written
     */
    public static void writeWhereItDiffers(Path file, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(file) && Files.size(file) == bytes.length && Arrays.equals(Files.readAllBytes(file), bytes)) {
            return;
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, bytes);
    }

    // The mappings of the names of packages to the sources of a library below a directory
    private static List<String> paths(Map<String, String> names, String directory) {
        List<String> paths = new ArrayList<>();
        names.forEach((name, path) -> paths.add(jsonString(name) + ": [" + jsonString("./" + directory + "/" + path) + "]"));
        return paths;
    }

    private static String jsonString(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /**
     * Has each module carry its source map, in the comment at its end, for a debugger: it then shows the TypeScript
     * source of a module and stops where a breakpoint is set in it. Without this the modules name a map the
     * compiler wrote beside them, which is not kept.
     *
     * @param addresses Gives the address a debugger finds a source by, as the {@code file:} address of the file,
     *     for the path of the source below the source directory; null where the path is all there is. Null to
     *     leave the modules as the compiler emits them.
     * @return This compiler
     */
    public TypeScriptCompiler sourceMaps(@Nullable Function<String, @Nullable String> addresses) {
        this.sourceAddresses.set(addresses);
        return this;
    }

    /**
     * @param tsc The executable of the TypeScript compiler
     * @param project The project directory. A configuration is written to it if it has none.
     * @return The compiler
     */
    public static TypeScriptCompiler start(Path tsc, Path project) {
        return start(tsc, project, Map.of());
    }

    /**
     * @param tsc The executable of the TypeScript compiler
     * @param project The project directory. A configuration is written to it if it has none.
     * @param names The path of a source compiled before, without its ending, by the name of a package it is imported by
     * @return The compiler
     */
    public static TypeScriptCompiler start(Path tsc, Path project, Map<String, String> names) {
        try {
            Files.createDirectories(project.resolve(SOURCE_DIRECTORY));
            Path configuration = project.resolve(TSCONFIG_FILE);
            if (!Files.exists(configuration)) {
                Files.writeString(configuration, names.isEmpty() ? TSCONFIG : TSCONFIG.replace("    \"rootDir\"",
                    "    \"paths\": { " + String.join(", ", paths(names, SOURCE_DIRECTORY)) + " },\n    \"rootDir\""));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new TypeScriptCompiler(tsc, project);
    }

    /**
     * Compiles sources that are held in memory.
     *
     * @param sources The sources by their path below the source directory, for example {@code app/books.ts}. The
     *     directory of a source is the Java package of its types.
     * @return The model of the sources
     * @throws TypeScriptCompilationException If the sources do not compile
     */
    public Result compile(Map<String, String> sources) {
        return compile(sources, Map.of());
    }

    /**
     * Compiles sources that import from sources compiled before them, such as the tests of an application. Those
     * are read for what they declare and are not compiled again: their Java types are on the class path, and their
     * JavaScript is where the run time finds it. Their model is part of the result, so that a type of theirs is to
     * the sources what it was where it was compiled: data, an error, a class.
     *
     * @param sources The sources to compile, by their path below the source directory
     * @param library The sources they may import from, by their path below the source directory
     * @return The model of the sources and the JavaScript emitted for them
     * @throws TypeScriptCompilationException If the sources do not compile
     */
    public Result compile(Map<String, String> sources, Map<String, String> library) {
        return compile(sources, library, Map.of());
    }

    /**
     * Compiles sources that import from sources compiled before them, whose model the compilation that wrote their
     * Java types kept as a {@link TypeScriptModelFile file}. The model of such a source is the one that was kept:
     * what a type was taken to be when its Java type was written, also where the source leaves the type to the
     * compiler. The compiler then needs no more of the source than its declarations, which say nothing of
     * decorators and of what a method does.
     *
     * @param sources The sources to compile, by their path below the source directory
     * @param library The sources they may import from, or the declarations of those, by their path below the source
     *     directory
     * @param compiledBefore The model that was kept of sources they may import from, by the path {@code library}
     *     has the source or its declarations under. The name of the file of a module is the path of its source.
     * @return The model of the sources and the JavaScript emitted for them
     * @throws TypeScriptCompilationException If the sources do not compile
     */
    public Result compile(Map<String, String> sources, Map<String, String> library, Map<String, TypeScriptModel.Module> compiledBefore) {
        if (!client.getProcess().isAlive()) {
            // the process was ended where a request took too long, or died since the last compilation: a new one
            // serves this compilation, rather than every later one failing for the one that is gone
            client.close();
            client = TscApiClient.start(tsc, project);
        }
        try {
            return compileOnce(sources, library, compiledBefore);
        } catch (TscApiException e) {
            if (!e.isConnectionLost()) {
                throw e;
            }
            // The process died in a request, or between compilations: a compiler that serves many, as the one of
            // a dev mode or of the specifications of a JVM, starts a new one and compiles the sources once more.
            // Nothing of the old process is needed, since each compilation sends the sources it compiles.
            client.close();
            try {
                client = TscApiClient.start(tsc, project);
                return compileOnce(sources, library, compiledBefore);
            } catch (RuntimeException again) {
                again.addSuppressed(e);
                throw again;
            }
        }
    }

    /**
     * @return The process of the compiler that serves the next compilation
     */
    public ProcessHandle getProcess() {
        return client.getProcess();
    }

    // The server keeps every snapshot until it is released, a program and a checker each: one that serves a whole
    // test run or a session of development mode grows by tens of MB a compilation. Nothing of a compilation's result
    // refers to its snapshots, so they are released once it ends, whether it succeeds or fails.
    private Result compileOnce(Map<String, String> sources, Map<String, String> library, Map<String, TypeScriptModel.Module> compiledBefore) {
        try {
            return compileInSnapshots(sources, library, compiledBefore);
        } finally {
            releaseSnapshots();
        }
    }

    private void releaseSnapshots() {
        for (Long snapshot : openSnapshots) {
            try {
                client.request("release", Map.of(SNAPSHOT, snapshot));
            } catch (RuntimeException e) {
                // a server that failed or ended has released everything already, and the compilation's own failure
                // is the one to report
                break;
            }
        }
        openSnapshots.clear();
    }

    private Result compileInSnapshots(Map<String, String> sources, Map<String, String> library, Map<String, TypeScriptModel.Module> compiledBefore) {
        Map<String, String> files = new LinkedHashMap<>();
        Map<String, String> all = new LinkedHashMap<>();
        library.forEach((path, source) -> all.put(compilerPath(project.resolve(SOURCE_DIRECTORY).resolve(path)), source));
        sources.forEach((path, source) -> files.put(compilerPath(project.resolve(SOURCE_DIRECTORY).resolve(path)), source));
        all.putAll(files);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("openProjects", List.of(compilerPath(project.resolve(TSCONFIG_FILE))));
        request.put("fileSystem", Map.of("kind", "layer", FILES, all));
        JsonNode snapshot = client.request("createSnapshot", request);
        long snapshotId = TscResponse.member(snapshot, SNAPSHOT).getLongValue();
        openSnapshots.add(snapshotId);
        JsonNode opened = TscResponse.element(TscResponse.member(snapshot, "projects"), 0);
        if (opened == null) {
            throw new TypeScriptCompilationException(List.of("The compiler opened no project for " + project));
        }
        long projectId = TscResponse.member(opened, "handle").getLongValue();

        Map<String, Object> session = new LinkedHashMap<>();
        session.put(SNAPSHOT, snapshotId);
        session.put("project", projectId);
        List<String> errors = new ArrayList<>();
        List<JsonNode> withoutValues = new ArrayList<>();
        for (String method : List.of("getSyntacticDiagnostics", "getSemanticDiagnostics")) {
            Map<String, Object> params = new LinkedHashMap<>(session);
            params.put(FILES, List.copyOf(files.keySet()));
            for (JsonNode diagnostic : client.request(method, params).values()) {
                if (TscResponse.member(diagnostic, "category").getIntValue() != CATEGORY_ERROR) {
                    continue;
                }
                if (NO_VALUE_YET.contains(TscResponse.member(diagnostic, "code").getIntValue())) {
                    withoutValues.add(diagnostic);
                } else {
                    errors.add(describe(diagnostic));
                }
            }
        }
        errors.addAll(withoutValues(new Snapshot(snapshotId, projectId), withoutValues));
        if (!errors.isEmpty()) {
            throw new TypeScriptCompilationException(errors);
        }

        // The model that was kept of a source compiled before stands for the source, so its declarations are not read
        // a second time: the compiler has checked the sources against them, and that is all they are needed for.
        // Unless they declare an alias, which the model does not keep: an alias is another way to write a type, and
        // a signature that names it is read with the declaration of the alias at hand.
        String sourceRoot = compilerPath(project.resolve(SOURCE_DIRECTORY));
        Path sourceRootPath = Path.of(sourceRoot);
        List<String> libraryFiles = new ArrayList<>(all.keySet());
        libraryFiles.removeAll(files.keySet());
        Map<String, TypeScriptModel.Module> keptModules = new HashMap<>();
        List<String> read = new ArrayList<>();
        for (String file : libraryFiles) {
            TypeScriptModel.Module kept = compiledBefore.get(sourceRootPath.relativize(Path.of(file)).toString().replace(File.separatorChar, '/'));
            if (kept != null) {
                keptModules.put(file, new TypeScriptModel.Module(compilerPath(sourceRootPath.resolve(kept.fileName())), kept.packageName(), kept.types(),
                    kept.reassignedVariables(), kept.javaImports(), kept.lines(), kept.superArguments(), kept.documentation()));
            }
            if (kept == null || ALIAS.matcher(all.get(file)).find()) {
                read.add(file);
            }
        }
        // the sources compiled before come first, so that the model of each file is found by where the file is
        int before = read.size();
        read.addAll(files.keySet());
        Snapshot first = new Snapshot(snapshotId, projectId);
        List<TscSourceFile> parsed = parse(first, read);
        // the JavaScript is emitted from the sources as they were written, but for the decorators of Java annotations
        Map<String, String> sourceLines = new LinkedHashMap<>();
        Map<String, String> declarations = new LinkedHashMap<>();
        Map<String, String> javaScript = emit(emitted(first, all, parsed, files.keySet(), sourceRoot).params(), sources, sourceLines, declarations);
        Snapshot copy = annotated(first, all, parsed);
        TypeScriptModelExtractor extractor = copy == null
            ? new TypeScriptModelExtractor(client, snapshotId, projectId, sourceRoot)
            : new TypeScriptModelExtractor(client, copy.id(), copy.project(), sourceRoot);
        // the declarations of a source do not say that a name is an annotation, which its model does
        for (TypeScriptModel.Module kept : compiledBefore.values()) {
            for (TypeScriptModel.Type type : kept.types()) {
                if (type.isAnnotation()) {
                    extractor.declareAnnotation(type.qualifiedName());
                }
            }
        }
        List<TypeScriptModel.Module> modules = extractor.extract(copy == null ? parsed : parse(copy, read));
        Map<String, TypeScriptModel.Module> readModules = new HashMap<>();
        for (int i = 0; i < before; i++) {
            readModules.put(read.get(i), modules.get(i));
        }
        List<TypeScriptModel.Module> libraryModules = new ArrayList<>();
        for (String file : libraryFiles) {
            TypeScriptModel.Module kept = keptModules.get(file);
            libraryModules.add(kept != null ? kept : readModules.get(file));
        }
        return new Result(List.copyOf(modules.subList(before, modules.size())), List.copyOf(libraryModules), javaScript, sourceLines, declarations);
    }

    // An interface of the application names its Java interface where a decorator of a Java annotation takes a class,
    // @Replaces(Engine), and a class may be named there before it is declared: the decorator is not in the
    // JavaScript, so the name needs no value. Anywhere else such a name is an error.
    private List<String> withoutValues(Snapshot snapshot, List<JsonNode> diagnostics) {
        if (diagnostics.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (JsonNode diagnostic : diagnostics) {
            String name = TscResponse.member(diagnostic, FILE_NAME).getStringValue();
            if (!names.contains(name)) {
                names.add(name);
            }
        }
        Map<String, TscSourceFile> parsed = new HashMap<>();
        for (TscSourceFile file : parse(snapshot, names)) {
            parsed.put(file.fileName(), file);
        }
        List<String> errors = new ArrayList<>();
        for (JsonNode diagnostic : diagnostics) {
            TscSourceFile file = parsed.get(TscResponse.member(diagnostic, FILE_NAME).getStringValue());
            JsonNode start = TscResponse.member(diagnostic, "startPosition");
            int offset = file == null ? -1 : offset(file.text(), TscResponse.member(start, "line").getIntValue(), TscResponse.member(start, "character").getIntValue());
            if (file == null || offset < 0 || !JavaAnnotationDecorators.holds(file, offset)) {
                errors.add(describe(diagnostic));
            }
        }
        return errors;
    }

    private static int offset(String text, int line, int character) {
        int offset = 0;
        for (int i = 0; i < line; i++) {
            offset = text.indexOf('\n', offset) + 1;
            if (offset == 0) {
                return -1;
            }
        }
        return offset + character;
    }

    private List<TscSourceFile> parse(Snapshot snapshot, List<String> files) {
        List<TscSourceFile> parsed = new ArrayList<>();
        for (String file : files) {
            Map<String, Object> params = snapshot.params();
            params.put("file", file);
            parsed.add(new TscSourceFile(client.requestBinary("getSourceFile", params), syntax));
        }
        return parsed;
    }

    // The snapshot the JavaScript is emitted from: a copy of the sources without the decorators that apply a Java
    // annotation, with each await of a publisher of one result marked, with the functions that wait written to
    // keep the context of their call, and with the import of the console of its logger in a module that logs, if a
    // source has any of the four, and in a test file that mocks modules with the imports made to wait. A decorator
    // and such an import are taken out by spaces in their place, so what is put in is put in by the offsets of the source.
    private Snapshot emitted(Snapshot checked, Map<String, String> all, List<TscSourceFile> parsed, Set<String> files, String sourceRoot) {
        Map<String, String> removed = new LinkedHashMap<>(JavaAnnotationDecorators.removed(parsed, files));
        Map<String, List<SourceWraps.Wrap>> wraps = new LinkedHashMap<>();
        Map<String, ModuleMocks.Deferral> mocks = ModuleMocks.deferrals(parsed, files);
        for (TscSourceFile file : parsed) {
            ModuleMocks.Deferral deferral = mocks.get(file.fileName());
            if (deferral != null) {
                removed.put(file.fileName(), deferral.blank(removed.getOrDefault(file.fileName(), file.text())));
                wraps.computeIfAbsent(file.fileName(), ignored -> new ArrayList<>()).addAll(deferral.wraps());
            }
        }
        CatchClauses.changes(parsed, files).forEach((file, change) -> {
            String text = removed.get(file);
            if (text == null) {
                text = parsed.stream().filter(source -> source.fileName().equals(file)).findFirst().orElseThrow().text();
            }
            removed.put(file, change.blank(text));
            wraps.computeIfAbsent(file, ignored -> new ArrayList<>()).addAll(change.wraps());
        });
        SinglePublisherAwaits.marked(client, checked.params(), parsed, files).forEach((file, marks) -> wraps.computeIfAbsent(file, ignored -> new ArrayList<>()).addAll(marks));
        if (keepsContext()) {
            ContextAwaits.wraps(parsed, files).forEach((file, kept) -> wraps.computeIfAbsent(file, ignored -> new ArrayList<>()).addAll(kept));
        }
        ModuleConsoles.imports(parsed, files, sourceRoot).forEach((file, imported) -> wraps.computeIfAbsent(file, ignored -> new ArrayList<>()).addAll(imported));
        if (removed.isEmpty() && wraps.isEmpty()) {
            return checked;
        }
        Map<String, String> copy = new LinkedHashMap<>(all);
        copy.putAll(removed);
        copy.put(compilerPath(project.resolve(TYPES_DIRECTORY).resolve(EMITTED_HELPERS_FILE)), EMITTED_HELPERS);
        for (TscSourceFile file : parsed) {
            List<SourceWraps.Wrap> around = wraps.get(file.fileName());
            if (around != null) {
                copy.put(file.fileName(), SourceWraps.apply(copy.getOrDefault(file.fileName(), file.text()), around));
            }
        }
        Snapshot snapshot = open(copy);
        return snapshot == null ? checked : snapshot;
    }

    // on, unless the system property says false, which is there to measure what keeping the context costs
    private static boolean keepsContext() {
        return !"false".equalsIgnoreCase(System.getProperty(KEEP_CONTEXT));
    }

    /**
     * @return What stands for the form of the JavaScript this build emits: what was emitted in another form is not
     *     kept by a build that only compiles the sources that changed
     */
    public static String emittedForm() {
        return EMITTED_FORM + (keepsContext() ? "" : " without the context kept");
    }

    private @Nullable Snapshot open(Map<String, String> files) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("openProjects", List.of(compilerPath(project.resolve(TSCONFIG_FILE))));
        request.put("fileSystem", Map.of("kind", "layer", FILES, files));
        JsonNode snapshot = client.request("createSnapshot", request);
        openSnapshots.add(TscResponse.member(snapshot, SNAPSHOT).getLongValue());
        JsonNode opened = TscResponse.element(TscResponse.member(snapshot, "projects"), 0);
        if (opened == null) {
            return null;
        }
        return new Snapshot(TscResponse.member(snapshot, SNAPSHOT).getLongValue(), TscResponse.member(opened, "handle").getLongValue());
    }

    // The model is read from the syntax tree, where a type the author left to the compiler is not written. Such
    // types are written into a copy of the sources, which is opened as a snapshot of its own for the model to be
    // read from. Sources that say every type, and a copy that does not parse, are read as they are.
    private @Nullable Snapshot annotated(Snapshot checked, Map<String, String> all, List<TscSourceFile> parsed) {
        List<InferredTypes.Missing> missing = InferredTypes.missing(parsed);
        missing.removeIf(declaration -> !all.containsKey(declaration.file().fileName()));
        // what a source takes from an npm package, as a type a schema stands for, is written out as well
        Map<TscSourceFile, List<InferredTypes.Edit>> ofPackages = PackageTypes.write(client, checked.params(), parsed, all.keySet());
        if (missing.isEmpty() && ofPackages.isEmpty()) {
            return null;
        }
        // a source is found by the path the compiler names it by. A declaration of the Java API is parsed when the
        // type of something it declares is asked for, and no other file is: not the library of the language
        Map<String, TscSourceFile> sources = new HashMap<>();
        for (TscSourceFile source : parsed) {
            sources.put(source.path(), source);
        }
        String types = compilerPath(project.resolve(TYPES_DIRECTORY)).toLowerCase(Locale.ROOT) + "/";
        // nor are the sources compiled before that the model stands for, until one of them declares what is asked for
        Set<String> known = new HashSet<>();
        for (String file : all.keySet()) {
            known.add(file.toLowerCase(Locale.ROOT));
        }
        Map<String, String> inferred = new LinkedHashMap<>(InferredTypes.write(client, checked.params(), missing, path -> {
            String lower = path.toLowerCase(Locale.ROOT);
            if (!sources.containsKey(path) && (lower.startsWith(types) || known.contains(lower))) {
                Map<String, Object> params = checked.params();
                params.put("file", path);
                byte[] encoded = client.requestBinary("getSourceFile", params);
                if (encoded.length > 0) {
                    sources.put(path, new TscSourceFile(encoded, syntax));
                }
            }
            return sources.get(path);
        }, ofPackages));
        inferred.keySet().retainAll(all.keySet());
        if (inferred.isEmpty()) {
            return null;
        }
        Map<String, String> copy = new LinkedHashMap<>(all);
        copy.putAll(inferred);
        Snapshot second = open(copy);
        if (second == null) {
            return null;
        }
        Map<String, Object> params = second.params();
        params.put(FILES, List.copyOf(inferred.keySet()));
        // a copy that does not parse is read as the source is, and the others with what was written into them
        Set<String> unparsed = new HashSet<>();
        for (JsonNode diagnostic : client.request("getSyntacticDiagnostics", params).values()) {
            JsonNode file = TscResponse.optional(diagnostic, FILE_NAME);
            if (TscResponse.member(diagnostic, "category").getIntValue() == CATEGORY_ERROR) {
                if (file == null || !inferred.containsKey(file.getStringValue())) {
                    return null;
                }
                unparsed.add(file.getStringValue());
            }
        }
        if (unparsed.isEmpty()) {
            return second;
        }
        inferred.keySet().removeAll(unparsed);
        if (inferred.isEmpty()) {
            return null;
        }
        copy = new LinkedHashMap<>(all);
        copy.putAll(inferred);
        return open(copy);
    }

    // Asks the compiler for the JavaScript of the sources, and for their declarations. It writes both below the
    // output directory of the project, also for sources that are not files.
    private Map<String, String> emit(Map<String, Object> session, Map<String, String> sources, Map<String, String> sourceLines, Map<String, String> declarations) {
        JsonNode emitted = client.request("emit", session);
        JsonNode skipped = TscResponse.optional(emitted, "emitSkipped");
        if (skipped != null && skipped.getBooleanValue()) {
            // what keeps it from writing the declarations, as a protected member of a class that a function returns
            List<String> errors = new ArrayList<>();
            JsonNode diagnostics = TscResponse.optional(emitted, "diagnostics");
            if (diagnostics != null) {
                diagnostics.values().forEach(diagnostic -> errors.add(describe(diagnostic)));
            }
            throw new TypeScriptCompilationException(errors.isEmpty() ? List.of("The compiler emitted no JavaScript for " + project) : errors);
        }
        Map<String, String> javaScript = new LinkedHashMap<>();
        for (String path : sources.keySet()) {
            if (path.endsWith(DECLARATION_SUFFIX)) {
                continue;
            }
            String module = path.substring(0, path.lastIndexOf('.')) + ".js";
            Path file = project.resolve(OUTPUT_DIRECTORY).resolve(module);
            try {
                Path declaration = project.resolve(OUTPUT_DIRECTORY).resolve(declarationPath(path));
                if (Files.exists(declaration)) {
                    declarations.put(path, Files.readString(declaration));
                }
                String written = Files.readString(file);
                // the compiler writes the source map beside the module
                Path sourceMap = file.resolveSibling(file.getFileName() + ".map");
                if (Files.exists(sourceMap)) {
                    String map = Files.readString(sourceMap);
                    String table = SourceLines.table(map, path);
                    if (!table.isEmpty()) {
                        sourceLines.put("/" + module, table);
                    }
                    Function<String, @Nullable String> addresses = sourceAddresses.get();
                    if (addresses != null) {
                        written = SourceLines.inlined(written, map, addresses.apply(path));
                    }
                }
                javaScript.put("/" + module, written);
            } catch (IOException e) {
                throw new TypeScriptCompilationException(List.of("The compiler wrote no JavaScript for " + path + " to " + file));
            }
        }
        return javaScript;
    }

    /**
     * @param path The path of a source, such as {@code app/books.ts}
     * @return The path of its declarations, {@code app/books.d.ts}. A source that holds nothing but declarations is
     *     its own.
     */
    public static String declarationPath(String path) {
        return path.endsWith(DECLARATION_SUFFIX) || !path.endsWith(".ts") ? path : path.substring(0, path.length() - 3) + DECLARATION_SUFFIX;
    }

    @Override
    public void close() {
        client.close();
    }

    private String describe(JsonNode diagnostic) {
        JsonNode file = TscResponse.optional(diagnostic, FILE_NAME);
        JsonNode start = TscResponse.optional(diagnostic, "startPosition");
        String position = start == null ? "" : "(" + (TscResponse.member(start, "line").getIntValue() + 1) + ","
            + (TscResponse.member(start, "character").getIntValue() + 1) + ")";
        String name = file == null ? "" : relativeName(project, file.getStringValue()) + position + ": ";
        StringBuilder text = new StringBuilder(name).append("TS").append(TscResponse.member(diagnostic, "code").getIntValue()).append(": ")
            .append(TscResponse.member(diagnostic, "text").getStringValue());
        chain(diagnostic, 1, text);
        return text.toString();
    }

    /**
     * @param path A path of this file system
     * @return The path as the compiler writes and reads paths, with a slash between names on every system
     */
    static String compilerPath(Path path) {
        return slashed(path.toString(), File.separatorChar);
    }

    /**
     * @param path A path
     * @param separator What the path separates names with
     * @return The path with a slash between names
     */
    static String slashed(String path, char separator) {
        return separator == '/' ? path : path.replace(separator, '/');
    }

    /**
     * @param project The project directory
     * @param file The path of a file as the compiler names it
     * @return The path of the file in the project, with slashes, or the path as it is where the file is not on the
     *     root of the project, as on another drive
     */
    static String relativeName(Path project, String file) {
        try {
            Path path = Path.of(file);
            if (path.isAbsolute() == project.isAbsolute() && Objects.equals(path.getRoot(), project.getRoot())) {
                return compilerPath(project.relativize(path));
            }
        } catch (IllegalArgumentException e) {
            // no path of this file system, which InvalidPathException is as well
        }
        return file;
    }

    // What the compiler says below the first line of an error, each line further in than the one it explains: the
    // first line says that a type does not fit, and these say which member of it and why
    private static void chain(JsonNode diagnostic, int depth, StringBuilder text) {
        JsonNode chain = TscResponse.optional(diagnostic, "messageChain");
        if (chain == null || !chain.isArray()) {
            return;
        }
        for (JsonNode next : chain.values()) {
            JsonNode said = TscResponse.optional(next, "text");
            if (said != null && said.isString()) {
                text.append('\n').append("  ".repeat(depth)).append(said.getStringValue());
            }
            chain(next, depth + 1, text);
        }
    }

    /**
     * A snapshot of the project as the compiler opened it.
     *
     * @param id The snapshot
     * @param project The project in it
     */
    private record Snapshot(long id, long project) {

        Map<String, Object> params() {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put(SNAPSHOT, id);
            params.put("project", project);
            return params;
        }
    }

    /**
     * What a compilation produces.
     *
     * @param modules The model of every source
     * @param library The model of every source that was compiled before and that the sources may import from. No
     *     JavaScript is emitted for those.
     * @param javaScript The module emitted for every source, by the absolute path it is imported by at run time, for
     *     example {@code /app/books.js}
     * @param sourceLines For every module, by the same path, which line of the source each line of the JavaScript
     *     was emitted for: the table the run time reads to name the TypeScript line in a stack trace
     * @param declarations The declarations the compiler wrote for every source, by the path of the source: what the
     *     source exports, with every type written out, without decorators and without what a method does
     */
    public record Result(List<TypeScriptModel.Module> modules, List<TypeScriptModel.Module> library, Map<String, String> javaScript,
                         Map<String, String> sourceLines, Map<String, String> declarations) {

        /**
         * @param modules The model of every source
         * @param javaScript The module emitted for every source
         */
        public Result(List<TypeScriptModel.Module> modules, Map<String, String> javaScript) {
            this(modules, List.of(), javaScript, Map.of(), Map.of());
        }

        /**
         * @param modules The model of every source
         * @param javaScript The module emitted for every source
         * @param sourceLines For every module, which line of the source each line of the JavaScript was emitted for
         */
        public Result(List<TypeScriptModel.Module> modules, Map<String, String> javaScript, Map<String, String> sourceLines) {
            this(modules, List.of(), javaScript, sourceLines, Map.of());
        }
    }
}
