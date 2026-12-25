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
package io.micronaut.dev.compile;

import io.micronaut.dev.change.ClassStructure;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.tool.TypeScriptCompile;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The TypeScript compilations of a session, for {@link TypeScriptSourceCompiler}, which loads this class only when
 * {@code micronaut-inject-typescript} is present.
 *
 * <p>A compilation is a run of the compile tool a build runs, {@link TypeScriptCompile}, with the options of the
 * language as the tool's arguments: {@code --tsc}, {@code --node-modules}, {@code --packages}, {@code --name} and
 * {@code --work}, each followed by its value, and the {@code -A} options of the processors. The executable of the
 * TypeScript compiler is the one {@code --tsc} names, or else the system property {@value #TSC_PROPERTY}, or else
 * the environment variable {@value #TSC_ENVIRONMENT}. The processors and visitors are those of the launch
 * classpath, as they are those of the classpath the build runs the tool with.</p>
 *
 * <p>The tool keeps its output in {@code <output>-typescript} beside the class output, with its own files in
 * {@code <output>-typescript-work} unless {@code --work} names the directory, and compiles the sources that changed
 * since the compilation it kept them from and those that depend on what changed of them: every source where it
 * kept nothing, where the request is a full one, and where the class path, the options or the compiler are others.
 * After a compilation that
 * succeeded, the files that differ replace those of the class output and the files it no longer produces are
 * removed, as one {@link OutputTransaction}: the class output holds nothing but what this compiler wrote. A failed
 * compilation leaves it as it was. A request that changes nothing the last compilation of the output read has
 * nothing to do: the one that follows a Java change the sources were already compiled against, or a change of the
 * body of a Java method, which the sources do not read.</p>
 *
 * @author graemerocher
 * @since 5.4.0
 */
final class TypeScriptCompilation implements AutoCloseable {

    static final String TSC_PROPERTY = "micronaut.typescript.tsc";
    static final String TSC_ENVIRONMENT = "MICRONAUT_TYPESCRIPT_TSC";
    static final String NODE_MODULES_PROPERTY = "micronaut.typescript.node-modules";

    private static final String KEPT_SUFFIX = "-typescript";
    private static final String NATIVE_IMAGE_OPTION = "-Amicronaut.typescript.native.metadata";
    private static final String STAGING_SUFFIX = "-typescript.micronaut-dev-staging";
    private static final String WORK_SUFFIX = "-typescript-work";
    private static final String BACKUP_SUFFIX = "-typescript.micronaut-dev-backup";
    private static final String CLASS_SUFFIX = ".class";
    private static final String KEPT_PREFIX = "META-INF/micronaut/typescript/";
    private static final String WARNING = "warning: ";
    private static final String MANDATORY_WARNING = "mandatory_warning: ";
    private static final String ERROR = "error: ";
    // an error of the TypeScript compiler: the file, the line and the column, then the message
    private static final Pattern COMPILER_ERROR = Pattern.compile("(.+?\\.ts)\\((\\d+),(\\d+)\\): (.*)", Pattern.DOTALL);
    // what a processor reports for a source: its path below the source directory and the line, then the message
    private static final Pattern PROCESSOR_MESSAGE = Pattern.compile("(\\S+?\\.ts):(\\d+): (.*)", Pattern.DOTALL);

    private final TypeScriptCompile.Session session = new TypeScriptCompile.Session();
    // what the last compilation that succeeded read, by class output
    private final Map<Path, String> compiledInputs = new HashMap<>();
    // the class outputs compiled in this session: the first compilation of each compares every file of the output
    private final Set<Path> compiledOutputs = new HashSet<>();

    CompilationResult compile(CompilationRequest request) {
        long start = System.nanoTime();
        Path classOutput = request.classOutput();
        List<CompileDiagnostic> diagnostics = new ArrayList<>();
        Arguments arguments = Arguments.of(request.options(), diagnostics);
        List<Path> classpath = request.readClasspath().stream().map(entry -> entry.toAbsolutePath().normalize()).toList();
        if (classpath.contains(classOutput)) {
            diagnostics.add(error("The TypeScript sources compile into a class output of their own, and " + classOutput + " is the output of another language too: "
                + "name another directory with micronaut.dev.compile.typescript.output, among the reloadable ones"));
        }
        Path tsc = arguments.tsc();
        if (tsc == null) {
            diagnostics.add(error("No TypeScript compiler is named: development mode compiles the TypeScript sources with the tsc executable of TypeScript " + TscApiClient.COMPILER_VERSION + " that the system property "
                + TSC_PROPERTY + ", the environment variable " + TSC_ENVIRONMENT + " or the option --tsc of micronaut.dev.compile.typescript.options names"));
        } else if (!Files.isRegularFile(tsc)) {
            diagnostics.add(error("The TypeScript compiler " + tsc + " does not exist: the system property " + TSC_PROPERTY + ", the environment variable "
                + TSC_ENVIRONMENT + " or the option --tsc of micronaut.dev.compile.typescript.options names the tsc executable of TypeScript " + TscApiClient.COMPILER_VERSION));
        }
        if (tsc == null || !diagnostics.isEmpty()) {
            return new CompilationResult(CompilationResult.Status.FAILED, diagnostics, Set.of(), Set.of(), elapsed(start));
        }
        List<Path> roots = new ArrayList<>();
        for (SourceRoot root : request.sourceRoots()) {
            if (root.kind() == SourceKind.TYPESCRIPT && Files.isDirectory(root.path())) {
                roots.add(root.path());
            }
        }
        // the output the compile tool keeps between edits, of which the class output is a copy
        Path kept = sibling(classOutput, KEPT_SUFFIX);
        Path work = arguments.work() != null ? arguments.work() : sibling(classOutput, WORK_SUFFIX);
        Set<Path> sources = new LinkedHashSet<>();
        try {
            String inputs = inputs(roots, classpath, request.options(), tsc, arguments.nodeModules(), sources);
            // one name for the output, however the request writes its path
            Path compiledInto = classOutput.toAbsolutePath().normalize();
            if (!request.isFull() && Files.isDirectory(classOutput) && inputs.equals(compiledInputs.get(compiledInto))) {
                return new CompilationResult(CompilationResult.Status.NOTHING_TO_DO, diagnostics, Set.of(), Set.of(), elapsed(start));
            }
            // The tool compiles the sources that changed against what it kept of the others, also what the last
            // session kept: its record says what it was compiled with, the processors of the class path included.
            // The class output of a session that starts may be anything, so all of it is compared until it has once
            // been made what the tool keeps: a compilation that fails, or whose output cannot be copied, leaves that
            // to the next.
            boolean all = !compiledOutputs.contains(compiledInto) || request.isFull();
            if (request.isFull()) {
                OutputTransaction.deleteRecursively(kept);
            }
            // what a native image is told of the modules is nothing to an application that runs on the JVM, and it
            // changes with what a method reads: without it such an edit changes the module alone, and is patched in place
            List<String> processorOptions = new ArrayList<>(arguments.processorOptions());
            if (processorOptions.stream().noneMatch(option -> option.startsWith(NATIVE_IMAGE_OPTION + "="))) {
                processorOptions.add(NATIVE_IMAGE_OPTION + "=false");
            }
            TypeScriptCompile compile = new TypeScriptCompile(tsc, roots, classpath, kept, work,
                arguments.packages() != null ? arguments.packages() : TypeScriptCompile.DEFAULT_PACKAGES, processorOptions).session(session).incremental(true);
            if (arguments.nodeModules() != null) {
                compile.nodeModules(arguments.nodeModules());
            }
            if (arguments.name() != null) {
                compile.name(arguments.name());
            }
            if (arguments.testsIn() != null) {
                compile.testsIn(arguments.testsIn());
            }
            compile.sourceMaps(arguments.sourceMaps());
            List<String> messages = new ArrayList<>();
            boolean compiled = compile.run(messages::add);
            for (String message : messages) {
                diagnostics.add(diagnostic(message, roots, work));
            }
            if (!compiled) {
                if (diagnostics.stream().noneMatch(CompileDiagnostic::isError)) {
                    diagnostics.add(error("The TypeScript sources did not compile, and the compiler did not say why"));
                }
                return new CompilationResult(CompilationResult.Status.FAILED, diagnostics, sources, Set.of(), elapsed(start));
            }
            Mirrored mirrored;
            try {
                mirrored = mirror(kept, classOutput, all ? null : compile.getOutputChanges());
            } catch (IOException | RuntimeException e) {
                // the tool keeps what it compiled, and the class output has none of it: the changes of the next
                // compilation are changes of what the tool keeps, so the next compares every file
                compiledOutputs.remove(compiledInto);
                compiledInputs.remove(compiledInto);
                throw e;
            }
            compiledOutputs.add(compiledInto);
            compiledInputs.put(compiledInto, inputs);
            // the sources the tool compiled: those that changed, and those that depend on what changed of them
            Set<Path> compiledSources = new LinkedHashSet<>();
            for (String path : compile.getCompiledSources()) {
                for (Path root : roots) {
                    Path file = root.resolve(path);
                    if (sources.contains(file)) {
                        compiledSources.add(file);
                        break;
                    }
                }
            }
            CompilationResult.Status status = mirrored.changed().isEmpty() && mirrored.removed().isEmpty()
                ? CompilationResult.Status.NOTHING_TO_DO
                : CompilationResult.Status.SUCCESS;
            Set<String> classes = new LinkedHashSet<>(topLevelClasses(mirrored.changed()));
            classes.addAll(topLevelClasses(mirrored.removed()));
            return new CompilationResult(status, diagnostics, compiledSources, mirrored.removedOutputs(), elapsed(start), classes);
        } catch (IOException | RuntimeException e) {
            // the tool throws where it cannot read or write, and where the process of the compiler cannot be started or dies
            diagnostics.add(error(e.getMessage() != null ? e.getMessage() : e.toString()));
            return new CompilationResult(CompilationResult.Status.FAILED, diagnostics, sources, Set.of(), elapsed(start));
        }
    }

    @Override
    public void close() {
        session.close();
    }

    /**
     * Makes the class output what the tool keeps: the files that differ are copied into place, and those the tool
     * does not keep are removed, in one transaction.
     *
     * @param kept The output of the tool
     * @param classOutput The class output
     * @param changes What the last run of the tool wrote and removed, where the class output was what the tool kept
     *     before it; null to compare every file
     * @return What changed in the class output
     * @throws IOException If a file cannot be read or written
     */
    static Mirrored mirror(Path kept, Path classOutput, TypeScriptCompile.@Nullable Changes changes) throws IOException {
        Path staging = sibling(classOutput, STAGING_SUFFIX);
        OutputTransaction.deleteRecursively(staging);
        List<String> changed = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        try {
            Set<String> produced = changes == null ? relativeFiles(kept) : changes.written();
            for (String file : new TreeSet<>(produced)) {
                Path source = kept.resolve(file);
                Path target = classOutput.resolve(file);
                if (Files.isRegularFile(source) && (!Files.isRegularFile(target) || Files.mismatch(source, target) != -1L)) {
                    Path staged = staging.resolve(file);
                    Files.createDirectories(staged.getParent());
                    Files.copy(source, staged);
                    changed.add(file);
                }
            }
            for (String file : changes == null ? relativeFiles(classOutput) : new TreeSet<>(changes.removed())) {
                if (changes == null ? !produced.contains(file) : Files.isRegularFile(classOutput.resolve(file))) {
                    removed.add(file);
                }
            }
            if (changed.isEmpty() && removed.isEmpty()) {
                return new Mirrored(List.of(), List.of(), Set.of());
            }
            OutputTransaction transaction = new OutputTransaction(sibling(classOutput, BACKUP_SUFFIX));
            try {
                for (String file : removed) {
                    transaction.remove(classOutput.resolve(file));
                }
                transaction.promote(staging, classOutput);
                transaction.commit();
            } catch (IOException | UncheckedIOException e) {
                transaction.rollback(e);
                throw e;
            }
            Set<Path> removedOutputs = new LinkedHashSet<>(transaction.removed());
            removedOutputs.removeIf(Files::exists);
            return new Mirrored(changed, removed, removedOutputs);
        } finally {
            OutputTransaction.deleteRecursively(staging);
        }
    }

    /**
     * What a compilation reads, as a digest: the sources, the npm packages as they are installed, the classes of the directories of the classpath without
     * the bodies of their methods, what those directories keep of TypeScript sources compiled before, the jars by
     * their size and time, the options and the compiler. The same digest compiles to the same output, so an edit of
     * the body of a Java method does not compile the TypeScript sources again.
     */
    private static String inputs(List<Path> roots, List<Path> classpath, List<String> options, Path tsc, @Nullable Path nodeModules, Set<Path> sources) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        add(digest, tsc + "\n" + nodeModules + "\n" + TypeScriptCompile.installed(nodeModules) + "\n" + options + "\n");
        for (Path root : roots) {
            add(digest, "root " + root + "\n");
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(candidate -> candidate.toString().endsWith(".ts") && Files.isRegularFile(candidate)).sorted().toList()) {
                    sources.add(file);
                    add(digest, root.relativize(file) + "\n");
                    digest.update(Files.readAllBytes(file));
                }
            }
        }
        for (Path entry : classpath) {
            add(digest, "entry " + entry + "\n");
            if (Files.isDirectory(entry)) {
                for (String file : relativeFiles(entry)) {
                    if (file.endsWith(CLASS_SUFFIX)) {
                        add(digest, file + "\n");
                        digest.update(structure(Files.readAllBytes(entry.resolve(file))));
                    } else if (file.startsWith(KEPT_PREFIX)) {
                        add(digest, file + "\n");
                        digest.update(Files.readAllBytes(entry.resolve(file)));
                    }
                }
            } else if (Files.isRegularFile(entry)) {
                BasicFileAttributes attributes = Files.readAttributes(entry, BasicFileAttributes.class);
                add(digest, attributes.size() + " " + attributes.lastModifiedTime().toMillis() + "\n");
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    // What the sources read of a class: its declarations and annotations, and nothing of what its methods do
    private static byte[] structure(byte[] classFile) {
        try {
            return ClassStructure.structure(classFile);
        } catch (RuntimeException e) {
            return classFile;
        }
    }

    private static void add(MessageDigest digest, String text) {
        digest.update(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Reads a message of the tool: an error of the TypeScript compiler names the file and the place, and what the
     * Java compiler and the processors report says whether it is an error or a warning, a processor naming the
     * source by its path below the source directory.
     */
    static CompileDiagnostic diagnostic(String message, List<Path> roots, Path work) {
        CompileDiagnostic.Severity severity = CompileDiagnostic.Severity.ERROR;
        String text = message;
        if (text.startsWith(WARNING)) {
            severity = CompileDiagnostic.Severity.WARNING;
            text = text.substring(WARNING.length());
        } else if (text.startsWith(MANDATORY_WARNING)) {
            severity = CompileDiagnostic.Severity.WARNING;
            text = text.substring(MANDATORY_WARNING.length());
        } else if (text.startsWith(ERROR)) {
            text = text.substring(ERROR.length());
        } else {
            Matcher compiler = COMPILER_ERROR.matcher(text);
            if (compiler.matches()) {
                // a file the tool did not find under a source directory is named by its path in the work directory
                Path file = Path.of(compiler.group(1));
                return new CompileDiagnostic(severity, compiler.group(4), file.isAbsolute() ? file : work.resolve(file).normalize(),
                    Long.parseLong(compiler.group(2)), Long.parseLong(compiler.group(3)));
            }
        }
        Matcher processor = PROCESSOR_MESSAGE.matcher(text);
        if (processor.matches()) {
            for (Path root : roots) {
                Path file = root.resolve(processor.group(1));
                if (Files.isRegularFile(file)) {
                    return new CompileDiagnostic(severity, processor.group(3), file, Long.parseLong(processor.group(2)), 0);
                }
            }
        }
        return new CompileDiagnostic(severity, text, null, 0, 0);
    }

    /**
     * The top-level classes of class files, by binary name: {@code Foo} for {@code Foo$Inner.class} and for the
     * generated {@code $Foo$Definition.class}.
     */
    static Set<String> topLevelClasses(List<String> files) {
        Set<String> classes = new LinkedHashSet<>();
        for (String file : files) {
            if (!file.endsWith(CLASS_SUFFIX) || file.startsWith("META-INF/")) {
                continue;
            }
            String name = file.substring(0, file.length() - CLASS_SUFFIX.length());
            int slash = name.lastIndexOf('/');
            String packagePath = slash < 0 ? "" : name.substring(0, slash + 1);
            String simple = slash < 0 ? name : name.substring(slash + 1);
            if (simple.startsWith("$")) {
                simple = simple.substring(1);
            }
            int dollar = simple.indexOf('$');
            if (dollar > 0) {
                simple = simple.substring(0, dollar);
            }
            if (!simple.isEmpty() && !"module-info".equals(simple) && !"package-info".equals(simple)) {
                classes.add((packagePath + simple).replace('/', '.'));
            }
        }
        return classes;
    }

    private static Set<String> relativeFiles(Path directory) throws IOException {
        Set<String> files = new TreeSet<>();
        if (!Files.isDirectory(directory)) {
            return files;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.filter(Files::isRegularFile).forEach(file -> files.add(directory.relativize(file).toString().replace(File.separatorChar, '/')));
        }
        return files;
    }

    private static Path sibling(Path output, String suffix) {
        return output.resolveSibling(output.getFileName() + suffix);
    }

    private static CompileDiagnostic error(String message) {
        return new CompileDiagnostic(CompileDiagnostic.Severity.ERROR, message, null, 0, 0);
    }

    private static Duration elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos);
    }

    /**
     * What a compilation changed in the class output.
     *
     * @param changed The files moved into place, relative to the class output
     * @param removed The files removed, relative to the class output
     * @param removedOutputs The files removed, absolute
     */
    record Mirrored(List<String> changed, List<String> removed, Set<Path> removedOutputs) {
    }

    /**
     * The options of the language, read as the arguments of the compile tool.
     *
     * @param tsc The executable of the TypeScript compiler, null when nothing names it
     * @param nodeModules The directory of the npm packages of the project, or null
     * @param packages The prefixes of the Java packages to declare, null for those of the tool
     * @param name The name of the package other sources import these from, or null
     * @param work The directory the tool keeps to itself, null for the one beside the class output
     * @param testsIn The directory of the tests of the sources, which leaves the test files among them out, or null
     * @param sourceMaps Whether each module carries its source map, for a debugger
     * @param processorOptions The options of the processors, each as {@code -Aname=value}
     */
    record Arguments(@Nullable Path tsc, @Nullable Path nodeModules, @Nullable List<String> packages, @Nullable String name, @Nullable Path work,
                     @Nullable Path testsIn, boolean sourceMaps, List<String> processorOptions) {

        static Arguments of(List<String> options, List<CompileDiagnostic> diagnostics) {
            Map<String, String> named = new HashMap<>();
            List<String> processorOptions = new ArrayList<>();
            for (int i = 0; i < options.size(); i++) {
                String option = options.get(i);
                if (option.startsWith("-A")) {
                    processorOptions.add(option);
                } else if (Set.of("--tsc", "--node-modules", "--packages", "--name", "--work", "--tests-in", "--source-maps").contains(option) && i + 1 < options.size()) {
                    named.put(option, options.get(++i));
                } else {
                    diagnostics.add(error("Unknown option of the TypeScript compilation: " + option
                        + ". The options are --tsc, --node-modules, --packages, --name, --work, --tests-in and --source-maps, each followed by its value, and the -A options of the processors"));
                }
            }
            String tsc = named.get("--tsc");
            if (tsc == null) {
                tsc = System.getProperty(TSC_PROPERTY);
            }
            if (tsc == null || tsc.isBlank()) {
                tsc = System.getenv(TSC_ENVIRONMENT);
            }
            String nodeModules = named.get("--node-modules");
            if (nodeModules == null) {
                nodeModules = System.getProperty(NODE_MODULES_PROPERTY);
            }
            String packages = named.get("--packages");
            String work = named.get("--work");
            String testsIn = named.get("--tests-in");
            return new Arguments(
                tsc == null || tsc.isBlank() ? null : Path.of(tsc.strip()).toAbsolutePath().normalize(),
                nodeModules == null || nodeModules.isBlank() ? null : Path.of(nodeModules.strip()).toAbsolutePath().normalize(),
                packages == null ? null : Stream.of(packages.split(",")).map(String::strip).filter(prefix -> !prefix.isEmpty()).toList(),
                named.get("--name"),
                work == null ? null : Path.of(work).toAbsolutePath().normalize(),
                testsIn == null ? null : Path.of(testsIn).toAbsolutePath().normalize(),
                Boolean.parseBoolean(named.get("--source-maps")),
                processorOptions);
        }
    }
}
