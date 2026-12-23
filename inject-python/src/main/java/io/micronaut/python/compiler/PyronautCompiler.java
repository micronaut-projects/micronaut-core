/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.python.compiler;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.python.processing.PythonProcessingSession;
import io.micronaut.python.processing.PythonSourceVisitor;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.staticcompile.StaticCompilationDecision;
import io.micronaut.python.processing.staticcompile.StaticCompilationMode;
import io.micronaut.python.processing.typecheck.TypeCheckMode;

import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.annotation.processing.Processor;
import java.util.StringTokenizer;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Compiler for Python applications using Micronaut annotation processing.
 * This compiler can operate in two modes:
 * <ul>
 *   <li>In-memory mode: {@link #buildClassLoader()} - compiles to memory and returns a ClassLoader</li>
 *   <li>File system mode: {@link #compile()} - compiles to disk when targetDir is specified</li>
 * </ul>
 *
 * @author Micronaut
 * @since 5.2.0
 */
@Experimental
public final class PyronautCompiler {

    private static final Pattern JAVA_PACKAGE_PATTERN = Pattern.compile("^[a-z][a-zA-Z0-9_]*(\\.[a-z][a-zA-Z0-9_]*)*$");
    private static final String DEFAULT_PACKAGE_NAME = "pyronaut_application";

    /**
     * Serialises the profile report appends of the compilations running in this JVM (see
     * {@link #appendProfileReport}).
     */
    private static final Object PROFILE_REPORT_LOCK = new Object();

    private final String packageName;
    private final String pythonSrc;
    private final String pythonCode;
    private final String javaSrc;
    private final String applicationClass;
    private final File targetDir;
    private final List<File> annotationProcessorPath;
    private final List<File> classpath;
    private final List<File> runtimeClasspath;
    private final List<File> bootclasspath;
    private final ClassLoader parentClassLoader;
    private final Consumer<ClassElement> classElementCallback;
    private final Consumer<PythonDiagnostic> pythonDiagnosticCallback;
    private final Consumer<StaticCompilationDecision> staticCompilationDecisionCallback;
    private final List<String> compilerOptions;
    private final boolean verboseErrors;
    private final boolean compilePythonBytecode;
    private final File errorDumpDirectory;
    private final List<PythonSourceVisitor> pythonSourceVisitors;
    private final List<Processor> annotationProcessors;
    private final boolean incremental;
    private final File incrementalCacheDirectory;
    private final PythonIncrementalMode pythonIncrementalMode;
    private final PythonProcessingSession pythonProcessingSession;
    private final Consumer<IncrementalCompilationPlan> incrementalCompilationPlanCallback;
    private final File profileReportFile;
    private final Consumer<CompilationProfile> profileCallback;

    private PyronautCompiler(Builder builder) {
        this.packageName = builder.packageName;
        this.pythonSrc = builder.pythonSrc;
        this.pythonCode = builder.pythonCode;
        this.javaSrc = builder.javaSrc;
        this.applicationClass = builder.applicationClass;
        this.targetDir = builder.targetDir;
        this.annotationProcessorPath = builder.annotationProcessorPath != null ? List.copyOf(builder.annotationProcessorPath) : null;
        this.bootclasspath = builder.bootclasspath != null ? List.copyOf(builder.bootclasspath) : null;
        this.classpath = builder.classpath != null ? List.copyOf(builder.classpath) : null;
        this.runtimeClasspath = builder.runtimeClasspath != null ? List.copyOf(builder.runtimeClasspath) : null;
        this.parentClassLoader = builder.parentClassLoader != null ? builder.parentClassLoader : PyronautCompiler.class.getClassLoader();
        this.classElementCallback = builder.classElementCallback;
        this.pythonDiagnosticCallback = builder.pythonDiagnosticCallback;
        this.staticCompilationDecisionCallback = builder.staticCompilationDecisionCallback;
        this.compilerOptions = compilerOptions(builder.compilerOptions, builder.typeCheckMode, builder.staticCompilationMode, builder.staticCompilationReport);
        this.verboseErrors = builder.verboseErrors;
        this.compilePythonBytecode = builder.compilePythonBytecode;
        this.errorDumpDirectory = builder.errorDumpDirectory;
        this.annotationProcessors = builder.annotationProcessors == null ? List.of() : List.copyOf(builder.annotationProcessors);
        this.pythonSourceVisitors = builder.pythonSourceVisitors == null ? List.of() : List.copyOf(builder.pythonSourceVisitors);
        this.incremental = builder.incremental;
        this.incrementalCacheDirectory = builder.incrementalCacheDirectory;
        this.pythonIncrementalMode = builder.pythonIncrementalMode;
        this.pythonProcessingSession = builder.pythonProcessingSession;
        this.incrementalCompilationPlanCallback = builder.incrementalCompilationPlanCallback;
        this.profileReportFile = builder.profileReportFile;
        this.profileCallback = builder.profileCallback;
        validateConfiguration();
    }

    public static void main(String[] args) {
        String sourceDir = args[0];
        String destinationDir = args[1];

        PyronautCompiler.builder()
            .pythonSrc(sourceDir)
            .targetDir(new File(destinationDir))
            .build()
            .compile();
    }

    /**
     * Create a new builder for PyronautCompiler.
     *
     * @return A new builder instance
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Compile the application in-memory and return a ClassLoader containing the compiled classes.
     * This method is used when you want to load and run the application without writing to disk.
     *
     * @return A ClassLoader containing the compiled application classes
     * @throws IllegalStateException if processing fails
     */
    @SuppressWarnings("java:S1181") // an Error is caught only to keep it as the thrown failure, and is rethrown unchanged
    public ClassLoader buildClassLoader() {
        CompilationProfiler profiler = createProfiler();
        PyronautJavaCompiler compiler = createCompiler(profiler);
        if (classElementCallback != null) {
            compiler.setClassElementCallback(classElementCallback);
        }
        Throwable compilationFailure = null;
        try (var _ = CompilationProfiler.span(profiler, "compiler.build-class-loader")) {
            JavaFileObject[] sources = createJavaSources();
            Iterable<JavaFileObject> compiledClasses = compiler.compileInMemory(sources, classpath, bootclasspath, annotationProcessorPath, compilerOptions);
            // a runtime class loader created here is closed with the class loader returned
            URLClassLoader runtimeClassLoader = createRuntimeClassLoader();
            return new JavaFileObjectClassLoader(
                compiledClasses,
                runtimeClassLoader != null ? runtimeClassLoader : parentClassLoader,
                runtimeClassLoader
            );
        } catch (RuntimeException | Error e) {
            compilationFailure = e;
            throw e;
        } finally {
            finishProfile(profiler, compilationFailure);
        }
    }

    /**
     * The class loader of the runtime classpath, or {@code null} when there is none and the parent class loader
     * serves the compiled classes.
     */
    private @Nullable URLClassLoader createRuntimeClassLoader() {
        List<File> effectiveRuntimeClasspath = runtimeClasspath != null ? runtimeClasspath : classpath;
        if (effectiveRuntimeClasspath == null || effectiveRuntimeClasspath.isEmpty()) {
            return null;
        }
        URL[] urls = effectiveRuntimeClasspath.stream()
            .map(PyronautCompiler::toUrl)
            .toArray(URL[]::new);
        return new URLClassLoader(urls, parentClassLoader);
    }

    /**
     * The compiler options with the type-check mode, the static compilation mode and the report
     * directory passed to the annotation processor as its options.
     */
    private static List<String> compilerOptions(List<String> options,
                                                TypeCheckMode typeCheckMode,
                                                StaticCompilationMode staticCompilationMode,
                                                File staticCompilationReport) {
        if (typeCheckMode == null && staticCompilationMode == null && staticCompilationReport == null) {
            return options != null ? List.copyOf(options) : null;
        }
        Map<String, String> set = new LinkedHashMap<>();
        if (typeCheckMode != null) {
            set.put(TypeCheckMode.OPTION, typeCheckMode.optionValue());
        }
        if (staticCompilationMode != null) {
            set.put(StaticCompilationMode.OPTION, staticCompilationMode.optionValue());
        }
        if (staticCompilationReport != null) {
            set.put(StaticCompilationMode.REPORT_OPTION, staticCompilationReport.getAbsolutePath());
        }
        List<String> result = new ArrayList<>();
        if (options != null) {
            options.stream()
                .filter(option -> set.keySet().stream().noneMatch(name -> option.startsWith("-A" + name + "=")))
                .forEach(result::add);
        }
        set.forEach((name, value) -> result.add("-A" + name + "=" + value));
        return List.copyOf(result);
    }

    private static URL toUrl(File file) {
        try {
            return file.toURI().toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("Invalid classpath entry: " + file, e);
        }
    }

    /**
     * Compile the application to the file system.
     * Requires that targetDir was specified in the builder.
     *
     * @throws IllegalStateException if targetDir is not set or processing fails
     */
    @SuppressWarnings("java:S1181") // an Error is caught only to keep it as the thrown failure, and is rethrown unchanged
    public void compile() {
        if (targetDir == null) {
            throw new IllegalStateException("targetDir must be specified for file system processing mode");
        }
        CompilationProfiler profiler = createProfiler();
        PyronautJavaCompiler compiler = createCompiler(profiler);
        Throwable compilationFailure = null;
        try (var _ = CompilationProfiler.span(profiler, "compiler.compile")) {
            compile(compiler);
        } catch (RuntimeException | Error e) {
            compilationFailure = e;
            throw e;
        } finally {
            finishProfile(profiler, compilationFailure);
        }
    }

    private void compile(PyronautJavaCompiler compiler) {
        if (!incremental) {
            JavaFileObject[] sources = createJavaSources();
            compiler.compileToDisk(targetDir, sources, classpath, bootclasspath, annotationProcessorPath, compilerOptions);
            return;
        }

        File cacheDirectory = incrementalCacheDirectory != null
            ? incrementalCacheDirectory
            : defaultIncrementalCacheDirectory();
        List<String> incrementalCompilerOptions = incrementalCompilerOptions();
        IncrementalCompilation incrementalCompilation = new IncrementalCompilation(
            javaSrc,
            pythonSrc,
            pythonCode,
            getPackageName(),
            applicationClass,
            targetDir,
            cacheDirectory,
            classpath,
            bootclasspath,
            annotationProcessorPath,
            incrementalCompilerOptions,
            compilePythonBytecode,
            annotationProcessors,
            pythonSourceVisitors,
            pythonIncrementalMode
        );
        Set<String> aggregatingSources = Set.of();
        IncrementalCompilation.Plan plan = incrementalCompilation.plan();
        if (!plan.upToDate()) {
            aggregatingSources = compiler.aggregatingSources(
                targetDir,
                classpath,
                annotationProcessorPath,
                javaSrc,
                pythonSrc
            );
            plan = incrementalCompilation.plan(aggregatingSources);
        }
        notifyIncrementalCompilationPlan(plan);
        if (plan.upToDate()) {
            return;
        }
        try {
            IncrementalCompilationTrace compilationTrace = compileIncrementally(
                compiler,
                incrementalCompilation,
                plan,
                incrementalCompilerOptions
            );
            if (!plan.fullRebuild()
                && (!compilationTrace.processorCompatible()
                    || !compilationTrace.contractViolatingOutputs().isEmpty())) {
                incrementalCompilation.invalidate();
                if (!annotationProcessors.isEmpty()) {
                    incrementalCompilation.prepareOutput(incrementalCompilation.plan());
                    throw new PyronautCompilerException(
                        "An explicitly supplied annotation processor violated its incremental "
                            + "contract; the output was cleaned and must be compiled again with "
                            + "fresh processor instances"
                    );
                }
                plan = incrementalCompilation.plan(aggregatingSources);
                notifyIncrementalCompilationPlan(plan);
                compilationTrace = compileIncrementally(
                    compiler,
                    incrementalCompilation,
                    plan,
                    incrementalCompilerOptions
                );
            }
            incrementalCompilation.complete(plan, compilationTrace);
        } catch (RuntimeException e) {
            incrementalCompilation.invalidate();
            throw e;
        }
    }

    private void notifyIncrementalCompilationPlan(IncrementalCompilation.Plan plan) {
        if (incrementalCompilationPlanCallback == null) {
            return;
        }
        List<Path> sources = plan.affectedSources().stream()
            .filter(plan.currentSources()::containsKey)
            .map(Path::of)
            .sorted()
            .toList();
        incrementalCompilationPlanCallback.accept(new IncrementalCompilationPlan(
            plan.upToDate(),
            plan.fullRebuild(),
            sources
        ));
    }

    private IncrementalCompilationTrace compileIncrementally(
        PyronautJavaCompiler compiler,
        IncrementalCompilation incrementalCompilation,
        IncrementalCompilation.Plan plan,
        List<String> incrementalCompilerOptions
    ) {
        incrementalCompilation.prepareOutput(plan);
        compiler.setProcessAggregatingPythonVisitors(plan.fullRebuild() || plan.aggregating());
        boolean includeGeneratedApplication = applicationClass == null
            && (plan.fullRebuild()
                || plan.affectsPythonSources()
                || plan.aggregatingAffectsPythonSources());
        if (plan.fullRebuild() || !plan.processesAllPythonSources()) {
            compiler.setIncrementalPythonSources(
                plan.fullRebuild() ? null : plan.pythonSources()
            );
        }
        JavaFileObject[] sources = createJavaSources(plan.javaSources(), includeGeneratedApplication);
        if (sources.length == 0) {
            return IncrementalCompilationTrace.empty();
        }
        List<File> effectiveClasspath = plan.fullRebuild()
            ? classpath
            : appendClasspath(classpath, targetDir);
        return compiler.compileToDisk(
            targetDir,
            sources,
            effectiveClasspath,
            bootclasspath,
            annotationProcessorPath,
            incrementalCompilerOptions
        );
    }

    private File defaultIncrementalCacheDirectory() {
        File absoluteTarget = targetDir.getAbsoluteFile();
        File parent = absoluteTarget.getParentFile();
        if (parent == null) {
            parent = new File(".").getAbsoluteFile();
        }
        return new File(parent, "." + absoluteTarget.getName() + "-incremental");
    }

    private static List<File> appendClasspath(List<File> classpath, File entry) {
        Set<File> result = new LinkedHashSet<>();
        if (classpath != null) {
            result.addAll(classpath);
        }
        result.add(entry);
        return List.copyOf(result);
    }

    private List<String> incrementalCompilerOptions() {
        List<String> options = new ArrayList<>();
        if (compilerOptions != null) {
            compilerOptions.stream()
                .filter(option -> !option.startsWith("-Amicronaut.processing.incremental="))
                .forEach(options::add);
        }
        options.add("-Amicronaut.processing.incremental=true");
        return List.copyOf(options);
    }

    private @Nullable CompilationProfiler createProfiler() {
        if (profileReportFile == null && profileCallback == null) {
            return null;
        }
        CompilationProfiler profiler = new CompilationProfiler();
        profiler.attribute("target", targetDir == null ? "memory" : targetDir.getAbsolutePath());
        profiler.attribute("incremental", Boolean.toString(incremental));
        profiler.attribute("session", Boolean.toString(pythonProcessingSession != null));
        return profiler;
    }

    /**
     * Ends the profile of a compilation that failed with the given throwable, or succeeded when it is
     * null. The profile is diagnostics: a failure to inventory the output, to hand the profile to the
     * callback or to write the report must not replace the compilation failure the caller needs to
     * see, so it is attached to it as suppressed and only propagates when the compilation succeeded.
     */
    @SuppressWarnings("java:S1181") // an Error from the profile must not escape past the compilation failure either
    private void finishProfile(@Nullable CompilationProfiler profiler, @Nullable Throwable compilationFailure) {
        if (profiler == null) {
            return;
        }
        try {
            finishProfile(profiler);
        } catch (RuntimeException | Error e) {
            if (compilationFailure == null) {
                throw e;
            }
            if (compilationFailure != e) {
                compilationFailure.addSuppressed(e);
            }
        }
    }

    private void finishProfile(CompilationProfiler profiler) {
        if (targetDir != null) {
            try (var _ = profiler.phase("compiler.inventory")) {
                profiler.inventory(targetDir.toPath());
            }
        }
        CompilationProfile profile = profiler.finish();
        if (profileCallback != null) {
            profileCallback.accept(profile);
        }
        if (profileReportFile != null) {
            appendProfileReport(profile);
        }
    }

    /**
     * Appends one profile block to the report file as a whole. Gradle runs the Python compile tasks of
     * several projects concurrently, each in its own worker process, and one absolute report path sends
     * all of them to this file; the block is therefore written under a lock held for the whole append,
     * so the blocks of concurrent compilations never interleave. The monitor covers the threads of one
     * JVM, which the file lock of a channel does not (it is held by the process), and the file lock
     * covers the worker processes.
     */
    private void appendProfileReport(CompilationProfile profile) {
        byte[] block = (profile.render() + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        Path report = profileReportFile.toPath().toAbsolutePath();
        synchronized (PROFILE_REPORT_LOCK) {
            try {
                if (report.getParent() != null) {
                    Files.createDirectories(report.getParent());
                }
                try (FileChannel channel = FileChannel.open(report, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     var _ = channel.lock()) {
                    channel.position(channel.size());
                    ByteBuffer buffer = ByteBuffer.wrap(block);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to write the compilation profile to " + profileReportFile, e);
            }
        }
    }

    private PyronautJavaCompiler createCompiler(@Nullable CompilationProfiler profiler) {
        PyronautJavaCompiler compiler = new PyronautJavaCompiler();
        compiler.setVerboseErrors(verboseErrors);
        if (errorDumpDirectory != null) {
            compiler.setErrorDumpDirectory(errorDumpDirectory);
        }
        compiler.setProfiler(profiler);
        compiler.setSourceSnapshotSupplier(() -> {
            try (var _ = CompilationProfiler.span(profiler, "compiler.source-snapshots")) {
                return createSourceSnapshots();
            }
        });
        compiler.setCompilePythonBytecode(compilePythonBytecode);
        compiler.setAnnotationProcessors(annotationProcessors);
        compiler.setPythonSourceVisitors(pythonSourceVisitors);
        compiler.setPythonProcessingSession(pythonProcessingSession);
        if (classElementCallback != null) {
            compiler.setClassElementCallback(classElementCallback);
        }
        if (pythonDiagnosticCallback != null) {
            compiler.setPythonDiagnosticCallback(pythonDiagnosticCallback);
        }
        if (staticCompilationDecisionCallback != null) {
            compiler.setStaticCompilationDecisionCallback(staticCompilationDecisionCallback);
        }
        return compiler;
    }

    private void validateConfiguration() {
        // Validate package name
        if (packageName != null && !JAVA_PACKAGE_PATTERN.matcher(packageName).matches()) {
            throw new IllegalArgumentException("Invalid package name: " + packageName);
        }
        if (packageName != null && !DEFAULT_PACKAGE_NAME.equals(packageName)) {
            // the runtime and dev mode look the generated main class up in the fixed package
            throw new IllegalArgumentException("Unsupported package name: " + packageName
                + ". The generated application class is always in the package " + DEFAULT_PACKAGE_NAME);
        }

        // Validate that at least one source language is specified
        if ((pythonSrc == null || pythonSrc.isEmpty())
            && (pythonCode == null || pythonCode.isEmpty())
            && (javaSrc == null || javaSrc.isEmpty())) {
            throw new IllegalArgumentException("At least one Python or Java source must be specified");
        }
    }

    private JavaFileObject[] createJavaSources() {
        return createJavaSources(null, true);
    }

    private JavaFileObject[] createJavaSources(Set<Path> selectedSources,
                                               boolean includeGeneratedApplication) {
        List<JavaFileObject> sources = new ArrayList<>();

        // Add user-provided Java sources if specified
        if (javaSrc != null && !javaSrc.isEmpty()) {
            try {
                addJavaSourcesFromDirectory(sources, Paths.get(javaSrc), selectedSources);
            } catch (IOException e) {
                throw new RuntimeException("Failed to read Java sources from: " + javaSrc, e);
            }
        }

        if (applicationClass != null && !applicationClass.isEmpty()) {
            // User provided application class - check if it exists in javaSrc
            if (javaSrc == null || javaSrc.isEmpty()) {
                throw new IllegalArgumentException("javaSrc must be specified when applicationClass is provided");
            }
            // The application class should already be in the sources list from javaSrc
        } else if (includeGeneratedApplication) {
            // Generate the default PyronautMain class
            String className = getPackageName() + ".PyronautMain";
            String sourceCode = generateMainClassSource();
            sources.add(new SimpleJavaFileObject(
                java.net.URI.create("string:///" + className.replace('.', '/') + ".java"),
                JavaFileObject.Kind.SOURCE
            ) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return sourceCode;
                }
            });
        }

        return sources.toArray(new JavaFileObject[0]);
    }

    private List<PyronautJavaCompiler.SourceSnapshot> createSourceSnapshots() {
        List<PyronautJavaCompiler.SourceSnapshot> snapshots = new ArrayList<>();
        if (pythonCode != null && !pythonCode.isEmpty()) {
            snapshots.add(new PyronautJavaCompiler.SourceSnapshot("python-code", "inline python code", pythonCode));
        }
        if (pythonSrc != null && !pythonSrc.isEmpty()) {
            StringTokenizer tokenizer = new StringTokenizer(pythonSrc, ",");
            while (tokenizer.hasMoreTokens()) {
                Path dir = Paths.get(tokenizer.nextToken().trim());
                if (!Files.isDirectory(dir)) {
                    continue;
                }
                try (Stream<Path> paths = Files.walk(dir)) {
                    paths.filter(Files::isRegularFile)
                        .filter(path -> path.toString().endsWith(".py"))
                        .forEach(path -> addSourceSnapshot(snapshots, path));
                } catch (IOException ignored) {
                    // Source reading failures will be reported by the annotation processor.
                }
            }
        }
        return snapshots;
    }

    private static void addSourceSnapshot(List<PyronautJavaCompiler.SourceSnapshot> snapshots, Path path) {
        try {
            snapshots.add(new PyronautJavaCompiler.SourceSnapshot(path.getFileName().toString(), path.toString(), Files.readString(path)));
        } catch (IOException ignored) {
            // Source reading failures will be reported by the annotation processor.
        }
    }

    private void addJavaSourcesFromDirectory(List<JavaFileObject> sources,
                                             Path dir,
                                             Set<Path> selectedSources) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }

        try (Stream<Path> paths = Files.walk(dir)) {
            paths.filter(Files::isRegularFile)
                 .filter(path -> path.toString().endsWith(".java"))
                 .filter(path -> selectedSources == null
                     || selectedSources.contains(normalizeSourcePath(path)))
                 .forEach(path -> {
                     try {
                         String content = Files.readString(path);
                         sources.add(new SimpleJavaFileObject(
                             path.toAbsolutePath().normalize().toUri(),
                             JavaFileObject.Kind.SOURCE
                         ) {
                             @Override
                             public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                                 return content;
                             }
                         });
                     } catch (IOException e) {
                         throw new RuntimeException("Failed to read Java source: " + path, e);
                     }
                 });
        }
    }

    private static Path normalizeSourcePath(Path path) {
        try {
            return path.toRealPath().normalize();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    private String generateMainClassSource() {
        boolean hasSrc = pythonSrc != null && !pythonSrc.isEmpty();
        boolean hasCode = pythonCode != null && !pythonCode.isEmpty();

        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(getPackageName()).append(";\n\n");
        sb.append("import io.micronaut.runtime.Micronaut;\n");
        if (!hasSrc && !hasCode) {
            sb.append("\nclass PyronautMain {\n");
            sb.append("    public static void main(String[] args) {\n");
            sb.append("        Micronaut.run(args);\n");
            sb.append("    }\n");
            sb.append("}\n");
            return sb.toString();
        }

        sb.append("import io.micronaut.context.python.annotation.PythonApplication;\n\n");
        sb.append("@PythonApplication(\n");

        if (hasSrc) {
            sb.append("    src = {");
            StringTokenizer tokenizer = new StringTokenizer(pythonSrc, ",");
            String separator = "";
            while (tokenizer.hasMoreTokens()) {
                sb.append(separator)
                    .append('"')
                    .append(escapeJavaString(tokenizer.nextToken().trim()))
                    .append('"');
                separator = ", ";
            }
            sb.append('}');
            if (hasCode) {
                sb.append(",\n");
            }
        }
        if (hasCode) {
            sb.append("    code = \"").append(escapeJavaString(pythonCode)).append("\"");
        }

        sb.append("\n)\n");
        sb.append("class PyronautMain {\n");
        sb.append("    public static void main(String[] args) {\n");
        sb.append("        Micronaut.run(args);\n");
        sb.append("    }\n");
        sb.append("}\n");

        return sb.toString();
    }

    private String getPackageName() {
        return DEFAULT_PACKAGE_NAME;
    }

    private String escapeJavaString(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    /**
     * Describes the source files selected by an incremental disk compilation.
     *
     * @param upToDate Whether no compilation is required
     * @param fullRebuild Whether all current sources must be compiled
     * @param sources The current source files selected for compilation
     * @since 5.2.0
     */
    @Experimental
    public record IncrementalCompilationPlan(boolean upToDate,
                                             boolean fullRebuild,
                                             List<Path> sources) {
        public IncrementalCompilationPlan {
            sources = List.copyOf(sources);
        }
    }

    /**
     * Builder for PyronautCompiler.
     */
    @Experimental
    public static final class Builder {
        private String packageName;
        private String pythonSrc;
        private String pythonCode;
        private String javaSrc;
        private String applicationClass;
        private File targetDir;
        private List<File> annotationProcessorPath;
        private List<File> bootclasspath;
        private List<File> classpath;
        private List<File> runtimeClasspath;
        private ClassLoader parentClassLoader;
        private List<String> compilerOptions;
        private Consumer<ClassElement> classElementCallback;
        private Consumer<PythonDiagnostic> pythonDiagnosticCallback;
        private TypeCheckMode typeCheckMode;
        private StaticCompilationMode staticCompilationMode;
        private File staticCompilationReport;
        private Consumer<StaticCompilationDecision> staticCompilationDecisionCallback;
        private boolean verboseErrors;
        private boolean compilePythonBytecode;
        private File errorDumpDirectory;
        private List<PythonSourceVisitor> pythonSourceVisitors;
        private List<Processor> annotationProcessors;
        private boolean incremental;
        private File incrementalCacheDirectory;
        private PythonIncrementalMode pythonIncrementalMode = PythonIncrementalMode.CONSERVATIVE;
        private PythonProcessingSession pythonProcessingSession;
        private Consumer<IncrementalCompilationPlan> incrementalCompilationPlanCallback;
        private File profileReportFile;
        private Consumer<CompilationProfile> profileCallback;

        private Builder() {
        }

        /**
         * Set the package name for the generated application class.
         * <p>
         * The class is always generated in {@code pyronaut_application}, where the runtime and dev mode
         * look it up, so any other package name is refused when the compiler is built.
         *
         * @param packageName The package name, {@code pyronaut_application}
         * @return This builder
         * @deprecated The package of the generated application class is fixed
         */
        @Deprecated(since = "5.3.0", forRemoval = true)
        public Builder packageName(String packageName) {
            this.packageName = packageName;
            return this;
        }

        /**
         * Set the Python source directory to scan for .py files.
         *
         * @param pythonSrc The Python source directory path
         * @return This builder
         */
        public Builder pythonSrc(String pythonSrc) {
            this.pythonSrc = pythonSrc;
            return this;
        }

        /**
         * Set the inline Python code to process.
         *
         * @param pythonCode The Python code
         * @return This builder
         */
        public Builder pythonCode(String pythonCode) {
            this.pythonCode = pythonCode;
            return this;
        }

        /**
         * Set the Java source directory to scan for .java files to include in processing.
         *
         * @param javaSrc The Java source directory path
         * @return This builder
         */
        public Builder javaSrc(String javaSrc) {
            this.javaSrc = javaSrc;
            return this;
        }

        /**
         * Set the fully qualified name of an existing application class annotated with @PythonApplication.
         * If specified, no Java source will be generated. Requires javaSrc to be set.
         *
         * @param applicationClass The application class name
         * @return This builder
         */
        public Builder applicationClass(String applicationClass) {
            this.applicationClass = applicationClass;
            return this;
        }

        /**
         * Set the target directory for file system processing mode.
         *
         * @param targetDir The target directory
         * @return This builder
         */
        public Builder targetDir(File targetDir) {
            this.targetDir = targetDir;
            return this;
        }

        /**
         * Set annotation processor path entries for processing.
         *
         * @param annotationProcessorPath The classpath files
         * @return This builder
         */
        public Builder annotationProcessorPath(List<File> annotationProcessorPath) {
            this.annotationProcessorPath = annotationProcessorPath;
            return this;
        }

        /**
         * Set additional classpath entries for processing.
         *
         * @param classpath The classpath files
         * @return This builder
         */
        public Builder classpath(List<File> classpath) {
            this.classpath = classpath;
            return this;
        }

        /**
         * Set classpath entries used by the in-memory application runtime.
         * When unset, the compile classpath is used for backward compatibility.
         *
         * @param runtimeClasspath The runtime classpath files
         * @return This builder
         */
        public Builder runtimeClasspath(List<File> runtimeClasspath) {
            this.runtimeClasspath = runtimeClasspath;
            return this;
        }

        /**
         * Set boot classpath entries.
         *
         * @param bootclasspath The boot classpath files
         * @return This builder
         */
        public Builder bootclasspath(List<File> bootclasspath) {
            this.bootclasspath = bootclasspath;
            return this;
        }

        /**
         * Set the parent classloader for in-memory processing results.
         * This lets generated application classes resolve user runtime dependencies
         * without requiring generated classes to be written to disk first.
         *
         * @param parentClassLoader The parent classloader
         * @return This builder
         */
        public Builder parentClassLoader(ClassLoader parentClassLoader) {
            this.parentClassLoader = parentClassLoader;
            return this;
        }

        /**
         * Set a callback to be invoked for each class element created during processing.
         * This is primarily used for testing purposes to capture class elements.
         *
         * @param classElementCallback The callback function
         * @return This builder
         */
        public Builder classElementCallback(Consumer<ClassElement> classElementCallback) {
            this.classElementCallback = classElementCallback;
            return this;
        }

        /**
         * Set a callback to be invoked for each problem found in the Python sources, such as an
         * unresolved import or a type checking failure, before it is reported by the compiler.
         *
         * @param pythonDiagnosticCallback The callback function
         * @return This builder
         * @since 5.3.0
         */
        public Builder pythonDiagnosticCallback(Consumer<PythonDiagnostic> pythonDiagnosticCallback) {
            this.pythonDiagnosticCallback = pythonDiagnosticCallback;
            return this;
        }

        /**
         * Set how the Python sources are type checked against the Java types they use. The mode is
         * passed to the annotation processor as the {@code micronaut.python.typecheck} option; when
         * unset, the option given through {@link #options(List)}, if any, applies.
         *
         * @param typeCheckMode The mode
         * @return This builder
         * @since 5.3.0
         */
        public Builder typeCheck(TypeCheckMode typeCheckMode) {
            this.typeCheckMode = typeCheckMode;
            return this;
        }

        /**
         * Set how much of the Python code is compiled to Java in the generated stubs. The mode is
         * passed to the annotation processor as the {@code micronaut.python.compile.static} option;
         * when unset, the option given through {@link #options(List)}, if any, applies. Static
         * compilation is experimental: a compilation that uses it prints one note saying so.
         *
         * @param staticCompilationMode The mode
         * @return This builder
         * @since 5.3.0
         */
        public Builder staticCompilation(StaticCompilationMode staticCompilationMode) {
            this.staticCompilationMode = staticCompilationMode;
            return this;
        }

        /**
         * Set the directory the static compilation report ({@code decisions.jsonl} and
         * {@code summary.txt}) is written to.
         *
         * @param directory The directory
         * @return This builder
         * @since 5.3.0
         */
        public Builder staticCompilationReport(File directory) {
            this.staticCompilationReport = directory;
            return this;
        }

        /**
         * Set a callback to be invoked for each static compilation decision, before the report is written.
         *
         * @param callback The callback function
         * @return This builder
         * @since 5.3.0
         */
        public Builder staticCompilationDecisionCallback(Consumer<StaticCompilationDecision> callback) {
            this.staticCompilationDecisionCallback = callback;
            return this;
        }

        /**
         * Sets compiler options.
         * @param compilerOptions the compiler options
         * @return this builder
         */
        public Builder options(List<String> compilerOptions) {
            this.compilerOptions = compilerOptions;
            return this;
        }

        /**
         * Include full diagnostics and stack traces in thrown compiler errors.
         *
         * @param verboseErrors Whether verbose errors should be thrown
         * @return this builder
         */
        public Builder verboseErrors(boolean verboseErrors) {
            this.verboseErrors = verboseErrors;
            return this;
        }

        /**
         * Enable generation of hash-based GraalPy bytecode for Python resources generated during
         * annotation processing. Source resources remain available alongside the bytecode. Disabling
         * this option does not suppress bytecode required for runtime compatibility.
         *
         * @param compilePythonBytecode Whether generated Python resources should include optional bytecode
         * @return This builder
         * @since 5.2.0
         */
        public Builder compilePythonBytecode(boolean compilePythonBytecode) {
            this.compilePythonBytecode = compilePythonBytecode;
            return this;
        }

        /**
         * Enable incremental disk compilation. Incremental compilation is disabled by default and
         * has no effect on {@link PyronautCompiler#buildClassLoader()}.
         *
         * @param incremental Whether disk compilation should reuse compatible previous outputs
         * @return This builder
         * @since 5.2.0
         */
        public Builder incremental(boolean incremental) {
            this.incremental = incremental;
            return this;
        }

        /**
         * Set the directory used to persist incremental compilation state. The directory must not
         * contain, or be contained by, the target output directory.
         *
         * @param incrementalCacheDirectory The incremental compilation state directory
         * @return This builder
         * @since 5.2.0
         */
        public Builder incrementalCacheDirectory(File incrementalCacheDirectory) {
            this.incrementalCacheDirectory = incrementalCacheDirectory;
            return this;
        }

        /**
         * Set a callback that receives each incremental disk compilation plan before it runs.
         * The callback is also invoked for full rebuild and up-to-date plans while incremental
         * compilation is enabled.
         *
         * @param callback The incremental compilation plan callback
         * @return This builder
         * @since 5.2.0
         */
        public Builder incrementalCompilationPlanCallback(
            Consumer<IncrementalCompilationPlan> callback) {
            this.incrementalCompilationPlanCallback = java.util.Objects.requireNonNull(
                callback,
                "callback"
            );
            return this;
        }

        /**
         * Set how incremental compilation handles dynamic or unresolved Python relationships.
         * Defaults to {@link PythonIncrementalMode#CONSERVATIVE}.
         *
         * @param pythonIncrementalMode The Python incremental dependency policy
         * @return This builder
         * @since 5.2.0
         */
        public Builder pythonIncrementalMode(PythonIncrementalMode pythonIncrementalMode) {
            this.pythonIncrementalMode = java.util.Objects.requireNonNull(
                pythonIncrementalMode,
                "pythonIncrementalMode"
            );
            return this;
        }

        /**
         * Reuse an initialized GraalPy context across serialized compiler invocations.
         *
         * <p>The caller owns the session and must close it after the final compilation.</p>
         *
         * @param pythonProcessingSession The reusable Python processing session
         * @return This builder
         * @since 5.2.0
         */
        public Builder pythonProcessingSession(PythonProcessingSession pythonProcessingSession) {
            this.pythonProcessingSession = java.util.Objects.requireNonNull(
                pythonProcessingSession,
                "pythonProcessingSession"
            );
            return this;
        }

        /**
         * Set the directory used for full compiler error dump files.
         *
         * <p>When not set, dumps are written to a {@code processor-error-dumps} directory next to
         * the target directory (for example {@code build/processor-error-dumps} for a target
         * directory of {@code build/classes}). In-memory compilation (no target directory) writes
         * to a freshly created private temporary directory. Dumps are never written under the
         * user's home directory.</p>
         *
         * @param errorDumpDirectory The dump directory, or {@code null} to use the default
         * @return this builder
         */
        public Builder errorDumpDirectory(File errorDumpDirectory) {
            this.errorDumpDirectory = errorDumpDirectory;
            return this;
        }

        /**
         * Supplies visitors for Python source metadata.
         *
         * @param pythonSourceVisitors visitors to invoke for Python source metadata in this compilation
         * @return this builder
         */
        public Builder pythonSourceVisitors(List<? extends PythonSourceVisitor> pythonSourceVisitors) {
            this.pythonSourceVisitors = List.copyOf(pythonSourceVisitors);
            return this;
        }

        /**
         * Supplies annotation processors used only for this compilation.
         *
         * @param annotationProcessors processors to invoke before standard Pyronaut processors
         * @return this builder
         */
        public Builder annotationProcessors(List<? extends Processor> annotationProcessors) {
            this.annotationProcessors = List.copyOf(annotationProcessors);
            return this;
        }

        /**
         * Profiles the compilation and appends the profile (phase timings, counters and the inventory of
         * the output) to the given file, one block of {@code key=value} lines per compilation. Off by
         * default: the compiler then records nothing.
         *
         * @param profileReportFile The file to append the profile to
         * @return this builder
         * @since 5.3.0
         */
        public Builder profileReportFile(File profileReportFile) {
            this.profileReportFile = profileReportFile;
            return this;
        }

        /**
         * Profiles the compilation and hands the profile to the callback when it ends.
         *
         * @param profileCallback The callback
         * @return this builder
         * @since 5.3.0
         */
        public Builder profileCallback(Consumer<CompilationProfile> profileCallback) {
            this.profileCallback = profileCallback;
            return this;
        }

        /**
         * Build the PyronautCompiler instance.
         *
         * @return A new PyronautCompiler
         */
        public PyronautCompiler build() {
            return new PyronautCompiler(this);
        }
    }
}
