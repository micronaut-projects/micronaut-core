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

import com.sun.source.util.JavacTask;
import io.micronaut.annotation.processing.AggregatingTypeElementVisitorProcessor;
import io.micronaut.annotation.processing.BeanDefinitionInjectProcessor;
import io.micronaut.annotation.processing.MixinVisitorProcessor;
import io.micronaut.annotation.processing.PackageElementVisitorProcessor;
import io.micronaut.annotation.processing.TypeElementVisitorProcessor;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.python.processing.PythonSourceVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.python.processing.PythonAnnotationProcessor;
import io.micronaut.python.processing.PythonProcessingSession;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;
import io.micronaut.python.processing.diagnostic.PythonDiagnostics;
import io.micronaut.python.processing.staticcompile.StaticCompilationDecision;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import javax.annotation.processing.Processor;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Utility class for compiling Java sources with Micronaut annotation processors.
 *
 * @author Micronaut
 * @since 5.2.0
 */
final class PyronautJavaCompiler {

    private static final Object COMPILATION_LOCK = new Object();
    /**
     * The codes javac gives the diagnostics an annotation processor reports through its {@code Messager}.
     */
    private static final Set<String> PROCESSOR_MESSAGE_CODES = Set.of(
        "compiler.note.proc.messager",
        "compiler.warn.proc.messager"
    );
    private static final String MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER = "micronaut.introspections.use.context.classloader";
    private static final String ISOLATING_PROCESSOR = "org.gradle.annotation.processing.isolating";
    private static final Pattern SOURCE_IN_MESSAGE = Pattern.compile("Python source \\[([^]]+)]");
    private static final Pattern LINE_IN_MESSAGE = Pattern.compile("line (\\d+)");
    private static final DateTimeFormatter DUMP_FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final String ERROR_DUMP_DIRECTORY_NAME = "processor-error-dumps";
    // No static field may hold a path derived from user.home, user.dir or java.io.tmpdir: this
    // package is initialised at build time in native images, so such a value would be baked in
    // from the image build host.

    private final @Nullable JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    private Consumer<ClassElement> classElementCallback;
    private Consumer<PythonDiagnostic> pythonDiagnosticCallback;
    private Consumer<StaticCompilationDecision> staticCompilationDecisionCallback;
    private boolean verboseErrors;
    private File errorDumpDirectory;
    private List<SourceSnapshot> sourceSnapshots = List.of();
    private java.util.function.Supplier<List<SourceSnapshot>> sourceSnapshotSupplier;
    private boolean compilePythonBytecode;
    private List<PythonSourceVisitor> pythonSourceVisitors = List.of();
    private List<Processor> annotationProcessors = List.of();
    private PythonProcessingSession pythonProcessingSession;
    private Set<String> incrementalPythonSources;
    private boolean processAggregatingPythonVisitors = true;
    private CompilationProfiler profiler;

    /**
     * Sets the profiler of the compilation, or null when it is not profiled.
     *
     * @param profiler The profiler
     */
    void setProfiler(CompilationProfiler profiler) {
        this.profiler = profiler;
    }

    /**
     * Set the callback to be invoked for each class element created during processing.
     * This is primarily used for testing purposes.
     *
     * @param callback The callback function
     */
    public void setClassElementCallback(Consumer<ClassElement> callback) {
        this.classElementCallback = callback;
    }

    /**
     * Set the callback to be invoked for each problem found in the Python sources.
     *
     * @param callback The callback function
     * @since 5.3.0
     */
    public void setPythonDiagnosticCallback(Consumer<PythonDiagnostic> callback) {
        this.pythonDiagnosticCallback = callback;
    }

    /**
     * Set the callback to be invoked for each static compilation decision.
     *
     * @param callback The callback function
     * @since 5.3.0
     */
    public void setStaticCompilationDecisionCallback(Consumer<StaticCompilationDecision> callback) {
        this.staticCompilationDecisionCallback = callback;
    }

    /**
     * Set whether compiler failures should include full diagnostics in the thrown message.
     *
     * @param verboseErrors Whether verbose errors should be thrown
     */
    public void setVerboseErrors(boolean verboseErrors) {
        this.verboseErrors = verboseErrors;
    }

    /**
     * Set the directory for full compiler error dump files.
     *
     * <p>When not set, dumps are written to a {@code processor-error-dumps} directory next to the
     * target directory, so they never end up inside the compiled class output. In-memory
     * compilation without a target directory writes to a freshly created private temporary
     * directory. The default is resolved when a dump is written, never at class initialisation
     * time.</p>
     *
     * @param errorDumpDirectory The dump directory, or {@code null} to use the default
     */
    public void setErrorDumpDirectory(File errorDumpDirectory) {
        this.errorDumpDirectory = errorDumpDirectory;
    }

    /**
     * Set source snapshots used for concise snippets.
     *
     * @param sourceSnapshots The source snapshots
     */
    public void setSourceSnapshots(List<SourceSnapshot> sourceSnapshots) {
        this.sourceSnapshots = sourceSnapshots == null ? List.of() : List.copyOf(sourceSnapshots);
        this.sourceSnapshotSupplier = null;
    }

    void setSourceSnapshotSupplier(java.util.function.Supplier<List<SourceSnapshot>> sourceSnapshotSupplier) {
        this.sourceSnapshots = List.of();
        this.sourceSnapshotSupplier = sourceSnapshotSupplier;
    }

    /**
     * Set whether the Python annotation processor should emit optional bytecode resources.
     * Disabling this option does not suppress bytecode required for runtime compatibility.
     *
     * @param compilePythonBytecode Whether optional bytecode resources should be emitted
     */
    public void setCompilePythonBytecode(boolean compilePythonBytecode) {
        this.compilePythonBytecode = compilePythonBytecode;
    }

    /**
     * Sets Python source visitors used for this compilation.
     * @param pythonSourceVisitors Python source visitors
     */
    public void setPythonSourceVisitors(List<PythonSourceVisitor> pythonSourceVisitors) {
        this.pythonSourceVisitors = List.copyOf(pythonSourceVisitors);
    }

    /**
     * Sets processors used only for this compilation.
     * @param annotationProcessors processors to run before standard processors
     */
    public void setAnnotationProcessors(List<Processor> annotationProcessors) {
        this.annotationProcessors = List.copyOf(annotationProcessors);
    }

    void setPythonProcessingSession(PythonProcessingSession pythonProcessingSession) {
        this.pythonProcessingSession = pythonProcessingSession;
    }

    /**
     * Restricts isolating Python processing to the supplied source paths.
     *
     * @param incrementalPythonSources The affected Python sources, or {@code null} for all sources
     */
    void setIncrementalPythonSources(Set<String> incrementalPythonSources) {
        this.incrementalPythonSources = incrementalPythonSources == null
            ? null
            : Set.copyOf(incrementalPythonSources);
    }

    void setProcessAggregatingPythonVisitors(boolean processAggregatingPythonVisitors) {
        this.processAggregatingPythonVisitors = processAggregatingPythonVisitors;
    }

    Set<String> aggregatingSources(File targetDir,
                                   List<File> classpath,
                                   List<File> annotationProcessorPath,
                                   String javaSrc,
                                   String pythonSrc) {
        Set<String> candidates = new LinkedHashSet<>();
        if (!pythonSourceVisitors.isEmpty()) {
            candidates.addAll(sourceFiles(null, pythonSrc));
        }
        for (Processor processor : annotationProcessors) {
            Set<String> supportedOptions = processor.getSupportedOptions();
            if (!supportedOptions.contains(ISOLATING_PROCESSOR)) {
                candidates.addAll(sourcesUsingAnnotations(
                    processor.getSupportedAnnotationTypes(),
                    javaSrc,
                    pythonSrc
                ));
            }
        }

        List<File> processorClasspath = mergeClasspath(annotationProcessorPath, classpath);
        ClassLoader classLoader = processorClassLoader(processorClasspath, targetDir);
        try {
            @SuppressWarnings({"rawtypes", "unchecked"})
            List<TypeElementVisitor<?, ?>> visitors = (List) SoftServiceLoader
                .load(TypeElementVisitor.class, classLoader)
                .disableFork()
                .collectAll();
            for (TypeElementVisitor<?, ?> visitor : visitors) {
                if (visitor.isEnabled()
                    && visitor.getVisitorKind() == TypeElementVisitor.VisitorKind.AGGREGATING) {
                    candidates.addAll(sourcesUsingAnnotations(
                        visitor.getSupportedAnnotationNames(),
                        javaSrc,
                        pythonSrc
                    ));
                }
            }
            return Set.copyOf(candidates);
        } catch (Exception | LinkageError e) {
            // Unknown visitor behavior must not be treated as isolating.
            return sourceFiles(javaSrc, pythonSrc);
        } finally {
            if (pythonProcessingSession == null) {
                closeClassLoader(classLoader);
            }
        }
    }

    static Set<String> sourcesUsingAnnotations(Set<String> annotationNames,
                                               String javaSrc,
                                               String pythonSrc) {
        if (annotationNames.contains("*")) {
            return sourceFiles(javaSrc, pythonSrc);
        }
        List<String> normalizedNames = annotationNames.stream()
            .flatMap(name -> annotationSearchTerms(name).stream())
            .distinct()
            .toList();
        Set<String> sources = new LinkedHashSet<>();
        for (java.nio.file.Path root : sourceRoots(javaSrc, pythonSrc)) {
            try (Stream<java.nio.file.Path> paths = Files.walk(root)) {
                paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java") || path.toString().endsWith(".py"))
                    .forEach(path -> {
                        try {
                            String source = normalizeAnnotationName(Files.readString(path));
                            if (normalizedNames.stream().anyMatch(source::contains)) {
                                sources.add(normalizeSourcePath(path));
                            }
                        } catch (IOException e) {
                            sources.add(normalizeSourcePath(path));
                        }
                    });
            } catch (IOException e) {
                return sourceFiles(javaSrc, pythonSrc);
            }
        }
        return Set.copyOf(sources);
    }

    private static List<String> annotationSearchTerms(String annotationName) {
        if (annotationName.endsWith(".*")) {
            String packageName = annotationName.substring(0, annotationName.length() - 2);
            String normalizedPackage = normalizeAnnotationName(packageName);
            if (packageName.startsWith("io.")) {
                return List.of(
                    normalizedPackage,
                    normalizeAnnotationName(packageName.substring("io.".length()))
                );
            }
            return List.of(normalizedPackage);
        }
        int separator = annotationName.lastIndexOf('.');
        String simpleName = separator == -1 ? annotationName : annotationName.substring(separator + 1);
        return List.of(normalizeAnnotationName(simpleName));
    }

    private static Set<String> sourceFiles(String javaSrc, String pythonSrc) {
        Set<String> sources = new LinkedHashSet<>();
        for (java.nio.file.Path root : sourceRoots(javaSrc, pythonSrc)) {
            try (Stream<java.nio.file.Path> paths = Files.walk(root)) {
                paths.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java") || path.toString().endsWith(".py"))
                    .map(PyronautJavaCompiler::normalizeSourcePath)
                    .forEach(sources::add);
            } catch (IOException e) {
                return sourceRoots(javaSrc, pythonSrc).stream()
                    .map(PyronautJavaCompiler::normalizeSourcePath)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            }
        }
        return Set.copyOf(sources);
    }

    private static String normalizeSourcePath(java.nio.file.Path path) {
        try {
            return path.toRealPath().normalize().toString();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize().toString();
        }
    }

    private static List<java.nio.file.Path> sourceRoots(String javaSrc, String pythonSrc) {
        List<java.nio.file.Path> roots = new ArrayList<>();
        if (javaSrc != null && !javaSrc.isBlank()) {
            roots.add(java.nio.file.Path.of(javaSrc));
        }
        if (pythonSrc != null && !pythonSrc.isBlank()) {
            StringTokenizer tokenizer = new StringTokenizer(pythonSrc, ",");
            while (tokenizer.hasMoreTokens()) {
                roots.add(java.nio.file.Path.of(tokenizer.nextToken().trim()));
            }
        }
        return roots.stream().filter(Files::isDirectory).toList();
    }

    private static String normalizeAnnotationName(String value) {
        StringBuilder normalized = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isLetterOrDigit(character)) {
                normalized.append(Character.toLowerCase(character));
            }
        }
        return normalized.toString();
    }

    /**
     * Compile sources to memory using in-memory file manager.
     *
     * @param sources The Java sources to compile
     * @param classpath Additional classpath entries (null to use system classpath)
     * @param bootclasspath Boot classpath (null to use the default)
     * @param annotationProcessorPath Annotation processor path
     * @return The compiled class files
     */
    Iterable<JavaFileObject> compileInMemory(JavaFileObject[] sources, List<File> classpath,
                                             List<File> bootclasspath,
                                             List<File> annotationProcessorPath,
                                             List<String> compilerOptions) {
        DiagnosticCollector<JavaFileObject> diagnosticCollector = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = requireCompiler().getStandardFileManager(diagnosticCollector, null, null)) {
            InMemoryJavaFileManager inMemoryJavaFileManager = new InMemoryJavaFileManager(fileManager);

            compileJava(sources, classpath, bootclasspath, annotationProcessorPath, compilerOptions, inMemoryJavaFileManager, diagnosticCollector);

            return inMemoryJavaFileManager.getOutputFiles();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to release the files of a compilation", e);
        }
    }

    /**
     * The class loader of the annotation processors for a compilation. A session keeps its class loader from one
     * compilation to the next, so it never holds the output of the compilations: a class it loaded from there would
     * be the one it serves after the source changed. The compiler itself resolves the output, through its class path.
     * A compilation without a session gets a new class loader each time and keeps the output on it, so a processor that
     * loads a class from there finds it only without a session.
     */
    private ClassLoader processorClassLoader(List<File> processorClasspath, @Nullable File outputDirectory) {
        try (var _ = CompilationProfiler.span(profiler, "javac.processor-class-loader")) {
            if (pythonProcessingSession == null) {
                return createAnnotationProcessorClassLoader(processorClasspath);
            }
            List<File> retained = withoutDirectory(processorClasspath, outputDirectory);
            return pythonProcessingSession.classLoader(retained, () -> createAnnotationProcessorClassLoader(retained));
        }
    }

    private static List<File> withoutDirectory(List<File> classpath, @Nullable File directory) {
        if (classpath == null || directory == null) {
            return classpath;
        }
        return classpath.stream()
            .filter(entry -> !isSameDirectory(entry, directory))
            .toList();
    }

    private static boolean isSameDirectory(File first, File second) {
        try {
            return first.isDirectory() && second.isDirectory() && Files.isSameFile(first.toPath(), second.toPath());
        } catch (IOException e) {
            return false;
        }
    }

    private IncrementalCompilationTrace compileJava(JavaFileObject[] sources,
                                                    List<File> classpath,
                                                    List<File> bootclasspath,
                                                    List<File> annotationProcessorPath,
                                                    List<String> compilerOptions,
                                                    JavaFileManager fileManager,
                                                    DiagnosticCollector<JavaFileObject> diagnosticCollector) {
        synchronized (COMPILATION_LOCK) {
            // System properties changed by annotation processors are restored one by one. Replacing
            // the whole property table would briefly expose an empty table to other threads of an
            // embedding JVM such as a build daemon.
            Map<String, String> originalSystemProperties = snapshotSystemProperties();
            try {
                return compileJavaIsolated(
                    sources,
                    classpath,
                    bootclasspath,
                    annotationProcessorPath,
                    compilerOptions,
                    fileManager,
                    diagnosticCollector
                );
            } finally {
                restoreSystemProperties(originalSystemProperties);
            }
        }
    }

    private IncrementalCompilationTrace compileJavaIsolated(JavaFileObject[] sources,
                                                            List<File> classpath,
                                                            List<File> bootclasspath,
                                                            List<File> annotationProcessorPath,
                                                            List<String> compilerOptions,
                                                            JavaFileManager fileManager,
                                                            DiagnosticCollector<JavaFileObject> diagnosticCollector) {
        List<File> processorClasspath = mergeClasspath(annotationProcessorPath, classpath);
        List<File> compileClasspath = effectiveClasspath(classpath);
        List<String> options = buildCompilerOptions(compileClasspath, bootclasspath, annotationProcessorPath, compilerOptions);
        java.nio.file.Path outputDirectory = fileManager instanceof TrackingJavaFileManager trackingFileManager
            ? trackingFileManager.targetDirectory()
            : null;
        ClassLoader classLoader = processorClassLoader(processorClasspath, outputDirectory == null ? null : outputDirectory.toFile());
        System.setProperty(VisitorContext.MICRONAUT_PROCESSING_USE_CONTEXT_CLASSLOADER, StringUtils.TRUE);
        System.setProperty(MICRONAUT_INTROSPECTIONS_USE_CONTEXT_CLASSLOADER, StringUtils.TRUE);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(classLoader);

        List<Processor> processors;
        try (var _ = CompilationProfiler.span(profiler, "javac.processors")) {
            processors = getAnnotationProcessors(classLoader, outputDirectory);
        } catch (RuntimeException | LinkageError e) {
            Thread.currentThread().setContextClassLoader(previous);
            if (pythonProcessingSession == null) {
                closeClassLoader(classLoader);
            } else {
                pythonProcessingSession.compilationFinished(false);
            }
            throw e;
        }

        boolean success;
        boolean completed = false;
        try {
            JavaCompiler.CompilationTask task = requireCompiler().getTask(
                null, // Writer for additional output
                fileManager, // File manager
                diagnosticCollector, // Diagnostic collector
                options, // Compiler options
                Collections.emptyList(), // Classes to process (none)
                Arrays.asList(sources) // Source files
            );

            // the tracker records the dependencies of an incremental compilation, which only a compilation
            // to a directory has, and counts the rounds and times the phases of a profiled one, in memory too
            TrackingJavaFileManager trackingFileManager = fileManager instanceof TrackingJavaFileManager tracking ? tracking : null;
            JavaCompilationTracker compilationTracker = null;
            if (task instanceof JavacTask javacTask && (trackingFileManager != null || profiler != null)) {
                compilationTracker = new JavaCompilationTracker(javacTask);
                compilationTracker.setProfiler(profiler);
                javacTask.addTaskListener(compilationTracker);
            }
            IncrementalProcessorTracker processorTracker = null;
            List<Processor> taskProcessors = processors;
            if (trackingFileManager != null && compilationTracker != null) {
                trackingFileManager.setSourceResolver(
                    compilationTracker::sourceKey,
                    compilationTracker::isPythonGeneratedSource
                );
                processorTracker = new IncrementalProcessorTracker(
                    compilationTracker,
                    trackingFileManager.targetDirectory()
                );
                taskProcessors = processorTracker.wrap(processors);
            }
            if (!taskProcessors.isEmpty()) {
                task.setProcessors(taskProcessors);
            }
            try (var _ = CompilationProfiler.span(profiler, "javac.task")) {
                success = task.call();
            }
            completed = true;
            if (success) {
                reportProcessorMessages(diagnosticCollector);
            }
            if (success && processorTracker != null) {
                return incrementalTrace(compilationTracker, processorTracker, trackingFileManager, processors);
            }
        } catch (RuntimeException e) {
            RuntimeException propagated = propagatedException(e);
            if (propagated != null) {
                throw propagated;
            }
            throw processingFailure(diagnosticCollector, e, outputDirectory);
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
            shutdownProcessors(processors);
            if (pythonProcessingSession == null) {
                closeClassLoader(classLoader);
            } else {
                pythonProcessingSession.compilationFinished(completed);
            }
        }
        if (!success) {
            throw processingFailure(diagnosticCollector, null, outputDirectory);
        }
        return IncrementalCompilationTrace.empty();
    }

    private IncrementalCompilationTrace incrementalTrace(JavaCompilationTracker compilationTracker,
                                                         IncrementalProcessorTracker processorTracker,
                                                         TrackingJavaFileManager trackingFileManager,
                                                         List<Processor> processors) {
        Map<String, Set<String>> outputs = new LinkedHashMap<>();
        mergeOutputs(outputs, trackingFileManager.outputs());
        mergeOutputs(outputs, processorTracker.isolatingOutputs());
        Set<String> pythonProcessorOutputs = new LinkedHashSet<>(trackingFileManager.pythonGeneratedOutputs());
        pythonProcessorOutputs.addAll(processorTracker.pythonProcessorOutputs());
        IncrementalCompilationTrace trace = compilationTracker.trace(outputs);
        return new IncrementalCompilationTrace(
            trace.analyzedSources(),
            trace.dependencies(),
            trace.declaredTypes(),
            trace.outputs(),
            processorTracker.aggregatingInputs(),
            processorTracker.aggregatingOutputs(),
            Set.copyOf(pythonProcessorOutputs),
            processorTracker.contractViolatingOutputs(),
            processorTracker.processorCompatible(),
            pythonTypeSources(processors)
        );
    }

    /**
     * Prints the notes and warnings the annotation processors reported through the {@code Messager}
     * of a successful compilation. The diagnostics of a compilation are collected rather than printed
     * as javac would, and were only reported when the compilation failed: a note such as the one naming
     * the option that copies the runtime annotations of a class, or a warning about an annotation that
     * could not be copied, was never seen. Javac's own notes and warnings (unchecked operations,
     * deprecation) are still left out.
     *
     * @param diagnosticCollector The diagnostics of the compilation
     */
    @SuppressWarnings("java:S106") // the compiler reports its diagnostics on the console, as javac does
    private static void reportProcessorMessages(DiagnosticCollector<JavaFileObject> diagnosticCollector) {
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics(diagnosticCollector)) {
            if (PROCESSOR_MESSAGE_CODES.contains(diagnostic.getCode())) {
                System.err.println(formatDiagnostic(diagnostic));
            }
        }
    }

    private static Map<String, String> snapshotSystemProperties() {
        Map<String, String> snapshot = new LinkedHashMap<>();
        for (String name : System.getProperties().stringPropertyNames()) {
            String value = System.getProperty(name);
            if (value != null) {
                snapshot.put(name, value);
            }
        }
        return snapshot;
    }

    private static void restoreSystemProperties(Map<String, String> original) {
        for (String name : System.getProperties().stringPropertyNames()) {
            if (!original.containsKey(name)) {
                System.clearProperty(name);
            }
        }
        for (Map.Entry<String, String> entry : original.entrySet()) {
            if (!entry.getValue().equals(System.getProperty(entry.getKey()))) {
                System.setProperty(entry.getKey(), entry.getValue());
            }
        }
    }

    private static void mergeOutputs(Map<String, Set<String>> destination,
                                     Map<String, Set<String>> source) {
        source.forEach((key, values) -> destination
            .computeIfAbsent(key, ignored -> new LinkedHashSet<>())
            .addAll(values));
    }

    private RuntimeException processingFailure(DiagnosticCollector<JavaFileObject> diagnosticCollector,
                                               RuntimeException exception,
                                               java.nio.file.Path outputDirectory) {
        List<Diagnostic<? extends JavaFileObject>> diagnostics = diagnostics(diagnosticCollector);
        String fullDetails = fullDetails(diagnostics, exception);
        DumpResult dumpResult = writeDump(fullDetails, outputDirectory);
        String message = verboseErrors
            ? verboseMessage(fullDetails, dumpResult)
            : conciseMessage(diagnostics, exception, dumpResult);
        if (exception == null) {
            return new RuntimeException(message);
        }
        Throwable cause = exception.getCause() == null ? exception : exception.getCause();
        return new RuntimeException(message, cause);
    }

    private static List<Diagnostic<? extends JavaFileObject>> diagnostics(DiagnosticCollector<JavaFileObject> diagnosticCollector) {
        try {
            return new ArrayList<>(diagnosticCollector.getDiagnostics());
        } catch (ConcurrentModificationException e) {
            return List.of();
        }
    }

    private String conciseMessage(List<Diagnostic<? extends JavaFileObject>> diagnostics,
                                  RuntimeException exception,
                                  DumpResult dumpResult) {
        Diagnostic<? extends JavaFileObject> primary = primaryDiagnostic(diagnostics);
        String primaryMessage = primaryErrorMessage(primary, exception);
        StringBuilder message = new StringBuilder("Pyronaut processing failed: ")
            .append(primaryMessage);
        if (PythonDiagnostics.isLocated(primaryMessage)) {
            // a Python diagnostic carries its own location and excerpt; the Java element it is
            // attributed to is only the application class, so the javac location would mislead
            appendOtherPythonDiagnostics(message, diagnostics, primary);
        } else {
            if (primary != null) {
                appendDiagnosticLocation(message, primary);
                appendSourceSnippet(message, primary);
            }
            appendPythonSnippet(message, primaryMessage);
        }
        appendDumpResult(message, dumpResult);
        return message.toString();
    }

    /**
     * Appends the other located Python diagnostics, so a build failing on several problems in the
     * Python sources shows all of them, not only the first.
     */
    private static void appendOtherPythonDiagnostics(StringBuilder message,
                                                     List<Diagnostic<? extends JavaFileObject>> diagnostics,
                                                     Diagnostic<? extends JavaFileObject> primary) {
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics) {
            if (diagnostic == primary || diagnostic.getKind() != Diagnostic.Kind.ERROR) {
                continue;
            }
            String other = cleanMessage(diagnostic.getMessage(Locale.getDefault()));
            if (PythonDiagnostics.isLocated(other)) {
                message.append(System.lineSeparator()).append(System.lineSeparator()).append(other);
            }
        }
    }

    private String verboseMessage(String fullDetails, DumpResult dumpResult) {
        StringBuilder message = new StringBuilder("Pyronaut processing failed with verbose diagnostics:")
            .append(System.lineSeparator())
            .append(System.lineSeparator())
            .append(fullDetails);
        appendDumpResult(message, dumpResult);
        return message.toString();
    }

    private static Diagnostic<? extends JavaFileObject> primaryDiagnostic(List<Diagnostic<? extends JavaFileObject>> diagnostics) {
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                return diagnostic;
            }
        }
        return diagnostics.isEmpty() ? null : diagnostics.get(0);
    }

    private static String primaryErrorMessage(Diagnostic<? extends JavaFileObject> primary, RuntimeException exception) {
        if (primary != null) {
            String message = cleanMessage(primary.getMessage(Locale.getDefault()));
            if (!message.isBlank()) {
                return message;
            }
        }
        if (exception != null && exception.getMessage() != null) {
            return cleanMessage(exception.getMessage());
        }
        return "Processing failed";
    }

    private static String cleanMessage(String message) {
        StringBuilder cleaned = new StringBuilder();
        for (String line : message.lines().toList()) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("at ") || trimmed.startsWith("Failed Trace:")) {
                continue;
            }
            if (!cleaned.isEmpty()) {
                cleaned.append(System.lineSeparator());
            }
            // the excerpt of a Python diagnostic aligns its caret with the source line, so it keeps its indentation
            cleaned.append(PythonDiagnostics.isExcerptLine(line) ? line.stripTrailing() : trimmed);
        }
        return cleaned.isEmpty() ? message.strip() : cleaned.toString();
    }

    private static void appendDiagnosticLocation(StringBuilder message, Diagnostic<? extends JavaFileObject> diagnostic) {
        JavaFileObject source = diagnostic.getSource();
        if (source == null || diagnostic.getLineNumber() == Diagnostic.NOPOS) {
            return;
        }
        message.append(System.lineSeparator())
            .append("Location: ")
            .append(source.getName())
            .append(':')
            .append(diagnostic.getLineNumber());
        if (diagnostic.getColumnNumber() != Diagnostic.NOPOS) {
            message.append(':').append(diagnostic.getColumnNumber());
        }
    }

    private static void appendSourceSnippet(StringBuilder message, Diagnostic<? extends JavaFileObject> diagnostic) {
        JavaFileObject source = diagnostic.getSource();
        if (source == null || diagnostic.getLineNumber() == Diagnostic.NOPOS) {
            return;
        }
        try {
            appendSnippet(message, source.getCharContent(true).toString(), (int) diagnostic.getLineNumber(), diagnostic.getColumnNumber(), "Java snippet");
        } catch (IOException ignored) {
            // Ignore unavailable source content in the concise message.
        }
    }

    private void appendPythonSnippet(StringBuilder message, String primaryMessage) {
        SourceSnapshot snapshot = findSourceSnapshot(primaryMessage);
        if (snapshot == null) {
            return;
        }
        int line = findLine(primaryMessage);
        message.append(System.lineSeparator())
            .append("Location: ")
            .append(snapshot.path())
            .append(':')
            .append(line)
            .append(System.lineSeparator())
            .append("Python source: ")
            .append(snapshot.path());
        appendSnippet(message, snapshot.content(), line, Diagnostic.NOPOS, "Python snippet");
    }

    private SourceSnapshot findSourceSnapshot(String message) {
        List<SourceSnapshot> snapshots = this.sourceSnapshots;
        if (snapshots.isEmpty() && sourceSnapshotSupplier != null) {
            snapshots = List.copyOf(sourceSnapshotSupplier.get());
            this.sourceSnapshots = snapshots;
            this.sourceSnapshotSupplier = null;
        }
        Matcher matcher = SOURCE_IN_MESSAGE.matcher(message);
        if (matcher.find()) {
            String sourceName = matcher.group(1);
            for (SourceSnapshot snapshot : snapshots) {
                if (snapshot.name().equals(sourceName) || snapshot.path().endsWith(sourceName)) {
                    return snapshot;
                }
            }
        }
        return snapshots.size() == 1 ? snapshots.get(0) : null;
    }

    private static int findLine(String message) {
        Matcher matcher = LINE_IN_MESSAGE.matcher(message);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        return 1;
    }

    private static void appendSnippet(StringBuilder message, String source, int line, long column, String title) {
        List<String> lines = source.lines().toList();
        if (line < 1 || line > lines.size()) {
            return;
        }
        String snippet = lines.get(line - 1);
        message.append(System.lineSeparator())
            .append(title)
            .append(':')
            .append(System.lineSeparator())
            .append(snippet);
        if (column != Diagnostic.NOPOS && column > 0) {
            message.append(System.lineSeparator());
            for (int i = 1; i < column; i++) {
                message.append(' ');
            }
            message.append('^');
        }
    }

    private String fullDetails(List<Diagnostic<? extends JavaFileObject>> diagnostics, RuntimeException exception) {
        StringBuilder details = new StringBuilder();
        details.append("Diagnostics:");
        if (diagnostics.isEmpty()) {
            details.append(System.lineSeparator()).append("No javac diagnostics were reported.");
        } else {
            for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics) {
                details.append(System.lineSeparator())
                    .append(formatDiagnostic(diagnostic));
            }
        }
        if (exception != null) {
            details.append(System.lineSeparator())
                .append(System.lineSeparator())
                .append("Exception:")
                .append(System.lineSeparator())
                .append(stackTrace(exception));
        }
        return details.toString();
    }

    private static String formatDiagnostic(Diagnostic<? extends JavaFileObject> diagnostic) {
        StringBuilder formatted = new StringBuilder()
            .append(diagnostic.getKind())
            .append(": ");
        JavaFileObject source = diagnostic.getSource();
        if (source != null) {
            formatted.append(source.getName());
            if (diagnostic.getLineNumber() != Diagnostic.NOPOS) {
                formatted.append(':').append(diagnostic.getLineNumber());
                if (diagnostic.getColumnNumber() != Diagnostic.NOPOS) {
                    formatted.append(':').append(diagnostic.getColumnNumber());
                }
            }
            formatted.append(": ");
        }
        formatted.append(diagnostic.getMessage(Locale.getDefault()));
        return formatted.toString();
    }

    private DumpResult writeDump(String details, java.nio.file.Path outputDirectory) {
        try {
            File dumpDirectory = resolveErrorDumpDirectory(outputDirectory);
            Files.createDirectories(dumpDirectory.toPath());
            File dumpFile = new File(
                dumpDirectory,
                "pyronaut-compiler-error-" + DUMP_FILE_TIMESTAMP.format(LocalDateTime.now(ZoneId.systemDefault())) + ".log"
            );
            Files.writeString(dumpFile.toPath(), details);
            return DumpResult.written(dumpFile);
        } catch (IOException | RuntimeException e) {
            return DumpResult.failed(e);
        }
    }

    /**
     * Resolve the dump directory for the current compilation. Resolved lazily so nothing derived
     * from the running JVM's environment is captured in a static initialiser.
     *
     * @param outputDirectory The compiled classes directory, or {@code null} for in-memory compilation
     * @return The dump directory
     */
    private File resolveErrorDumpDirectory(java.nio.file.Path outputDirectory) throws IOException {
        if (errorDumpDirectory != null) {
            return errorDumpDirectory;
        }
        if (outputDirectory != null) {
            return defaultErrorDumpDirectory(outputDirectory.toFile());
        }
        // A shared, predictable path under java.io.tmpdir would be writable by the first user only
        // and open to interference on multi-user hosts, so create a private directory per dump.
        return Files.createTempDirectory(
            "pyronaut-" + ERROR_DUMP_DIRECTORY_NAME + "-",
            ownerOnlyDirectoryAttributes()
        ).toFile();
    }

    private static FileAttribute<?>[] ownerOnlyDirectoryAttributes() {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[] {
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
            };
        }
        // Non-POSIX file systems (Windows) already place the temporary directory under the
        // user's own profile.
        return new FileAttribute<?>[0];
    }

    /**
     * The default dump directory for a target directory: a {@code processor-error-dumps} directory
     * next to it, in the same way the incremental cache sits next to the target directory. Dumps
     * are kept out of the target directory itself so that a later successful build cannot package
     * stale diagnostics with the compiled classes.
     *
     * @param targetDir The compiled classes directory
     * @return The dump directory
     */
    static File defaultErrorDumpDirectory(File targetDir) {
        File absoluteTarget = targetDir.getAbsoluteFile();
        File parent = absoluteTarget.getParentFile();
        return new File(parent == null ? absoluteTarget : parent, ERROR_DUMP_DIRECTORY_NAME);
    }

    private static void appendDumpResult(StringBuilder message, DumpResult dumpResult) {
        message.append(System.lineSeparator());
        if (dumpResult.file() != null) {
            message.append("Full error details were written to: ")
                .append(dumpResult.file().getAbsolutePath());
        } else {
            message.append("Full error details could not be written: ")
                .append(dumpResult.failureMessage());
        }
    }

    private static String stackTrace(Throwable throwable) {
        StringWriter writer = new StringWriter();
        throwable.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }

    private static void shutdownProcessors(List<Processor> processors) {
        for (Processor processor : processors) {
            if (processor instanceof AutoCloseable autoCloseable) {
                try {
                    autoCloseable.close();
                } catch (Exception e) {
                    // ignore
                }
            }
        }
    }

    /**
     * Compile sources to disk.
     *
     * @param targetDir The target directory for compiled classes
     * @param sources The Java sources to compile
     * @param classpath Additional classpath entries (null to use system classpath)
     * @param bootclasspath Boot classpath (null to use default)
     * @param annotationProcessorPath Annotation processor path
     */
    IncrementalCompilationTrace compileToDisk(File targetDir,
                                              JavaFileObject[] sources,
                                              List<File> classpath,
                                              List<File> bootclasspath,
                                              List<File> annotationProcessorPath,
                                              List<String> compilerOptions) {
        DiagnosticCollector<JavaFileObject> diagnosticCollector = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = requireCompiler().getStandardFileManager(diagnosticCollector, null, null)) {
            TrackingJavaFileManager trackingFileManager = new TrackingJavaFileManager(
                fileManager,
                targetDir.toPath()
            );

            // Set the class output location
            try {
                fileManager.setLocation(StandardLocation.CLASS_OUTPUT,
                    Collections.singletonList(targetDir));
            } catch (Exception e) {
                throw new RuntimeException("Failed to set output location", e);
            }

            return compileJava(
                sources,
                classpath,
                bootclasspath,
                annotationProcessorPath,
                compilerOptions,
                trackingFileManager,
                diagnosticCollector
            );
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to release the files of a compilation", e);
        }
    }

    private JavaCompiler requireCompiler() {
        if (compiler == null) {
            throw new IllegalStateException("No system Java compiler is available; ensure you are running on a JDK");
        }
        return compiler;
    }

    private List<String> buildCompilerOptions(List<File> classpath,
                                              List<File> bootClasspath,
                                              List<File> annotationProcessorPath,
                                              List<String> compilerOptions) {
        List<String> options = new ArrayList<>();
        if (CollectionUtils.isNotEmpty(classpath)) {
            addClasspathOption("-classpath", classpath, options);
        }
        if (CollectionUtils.isNotEmpty(annotationProcessorPath)) {
            addClasspathOption("--processor-path", annotationProcessorPath, options);
        } else {
            // inherit from classpath
            options.add("-proc:full");
        }
        if (CollectionUtils.isNotEmpty(bootClasspath)) {
            addClasspathOption("-bootclasspath", bootClasspath, options);
        }
        if (compilerOptions != null) {
            options.addAll(compilerOptions);
        }
        return options;
    }

    private static List<File> effectiveClasspath(List<File> classpath) {
        if (classpath == null || classpath.isEmpty()) {
            return classpath;
        }
        return mergeClasspath(defaultClasspath(), classpath);
    }

    private static List<File> defaultClasspath() {
        String javaClassPath = System.getProperty("java.class.path");
        if (javaClassPath == null || javaClassPath.isBlank()) {
            return List.of();
        }
        List<File> files = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(javaClassPath, File.pathSeparator);
        while (tokenizer.hasMoreTokens()) {
            String entry = tokenizer.nextToken();
            if (!entry.isBlank()) {
                files.add(new File(entry));
            }
        }
        return files;
    }

    private static List<File> mergeClasspath(List<File> first, List<File> second) {
        if (first == null || first.isEmpty()) {
            return second;
        }
        if (second == null || second.isEmpty()) {
            return first;
        }
        List<File> merged = new ArrayList<>(first);
        for (File file : second) {
            if (!merged.contains(file)) {
                merged.add(file);
            }
        }
        return merged;
    }

    private static void addClasspathOption(String option,
                                           List<File> classpath,
                                           List<String> options) {
        if (classpath == null || classpath.isEmpty()) {
            return;
        }
        options.add(option);
        var cp = new StringBuilder();
        for (File file : classpath) {
            if (!cp.isEmpty()) {
                cp.append(File.pathSeparator);
            }
            cp.append(file.getAbsolutePath());
        }
        var classpathString = cp.toString();
        options.add(classpathString);
    }

    /**
     * Get the list of Micronaut annotation processors to use.
     *
     * @return The processors
     */
    private @NonNull List<Processor> getAnnotationProcessors(ClassLoader classLoader,
                                                              java.nio.file.Path outputDirectory) {
        List<Processor> processors = new ArrayList<>();
        processors.addAll(annotationProcessors);
        processors.add(new MixinVisitorProcessor());
        processors.add(new PackageElementVisitorProcessor());
        processors.add(new TypeElementVisitorProcessor());
        processors.add(new AggregatingTypeElementVisitorProcessor());
        processors.add(new BeanDefinitionInjectProcessor());
        PythonAnnotationProcessor pythonProcessor = new PythonAnnotationProcessor();
        pythonProcessor.setClassLoader(classLoader);
        pythonProcessor.setCompilePythonBytecode(compilePythonBytecode);
        pythonProcessor.setPythonSourceVisitors(pythonSourceVisitors);
        pythonProcessor.setIncrementalSources(incrementalPythonSources);
        pythonProcessor.setProcessAggregatingVisitors(processAggregatingPythonVisitors);
        pythonProcessor.setOutputDirectory(outputDirectory);
        pythonProcessor.setProcessingSession(pythonProcessingSession);
        pythonProcessor.setProfiler(profiler);
        if (classElementCallback != null) {
            pythonProcessor.setClassElementCallback(classElementCallback);
        }
        if (pythonDiagnosticCallback != null) {
            pythonProcessor.setDiagnosticCallback(pythonDiagnosticCallback);
        }
        if (staticCompilationDecisionCallback != null) {
            pythonProcessor.setStaticCompilationDecisionCallback(staticCompilationDecisionCallback);
        }
        // Enable testing mode to ensure proper cleanup of GraalVM contexts
        // This prevents memory leaks in test environments
        processors.add(pythonProcessor);

        return processors;
    }

    /**
     * The path of the Python source each Java type the Python processing generated is built from.
     */
    private static Map<String, String> pythonTypeSources(List<Processor> processors) {
        Map<String, String> typeSources = new LinkedHashMap<>();
        for (Processor processor : processors) {
            if (processor instanceof PythonAnnotationProcessor pythonProcessor) {
                typeSources.putAll(pythonProcessor.generatedTypeSources());
            }
        }
        return typeSources;
    }

    private static RuntimeException propagatedException(RuntimeException exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof PyronautCompilerException propagated) {
                return propagated;
            }
            current = current.getCause();
        }
        return null;
    }

    static ClassLoader createAnnotationProcessorClassLoader(List<File> annotationProcessorPath) {
        return createAnnotationProcessorClassLoader(annotationProcessorPath, PythonAnnotationProcessor.class.getClassLoader());
    }

    static ClassLoader createAnnotationProcessorClassLoader(List<File> annotationProcessorPath, ClassLoader parent) {
        ClassLoader classLoader = parent;
        if (annotationProcessorPath != null) {
            List<URL> cp = annotationProcessorPath.stream().flatMap(f -> {
                try {
                    return Stream.of(f.toURI().toURL());
                } catch (MalformedURLException e) {
                    return Stream.empty();
                }
            }).toList();
            classLoader = new AnnotationProcessorClassLoader(cp.toArray(new URL[0]), classLoader);
        }
        return classLoader;
    }

    private static void closeClassLoader(ClassLoader classLoader) {
        if (classLoader instanceof URLClassLoader urlClassLoader) {
            try {
                urlClassLoader.close();
            } catch (IOException ignored) {
                // Nothing useful can be done while releasing a compiler class loader.
            }
        }
    }

    /**
     * Keeps application annotation processors isolated from processors bundled
     * with the launcher. Micronaut Data discovers its method matchers through
     * {@code RepositoryTypeElementVisitor.class.getClassLoader()}; if the
     * launcher has already loaded that visitor, a parent-first loader prevents
     * it from seeing an application's document processor service entries.
     */
    private static final class AnnotationProcessorClassLoader extends URLClassLoader {
        private static final List<String> CHILD_FIRST_PACKAGES = List.of(
            "io.micronaut.data.processor.",
            "io.micronaut.data.document."
        );

        private AnnotationProcessorClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!CHILD_FIRST_PACKAGES.stream().anyMatch(name::startsWith)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException ignored) {
                        loaded = super.loadClass(name, false);
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }
    }

    record SourceSnapshot(String name, String path, String content) {
    }

    private record DumpResult(File file, String failureMessage) {
        static DumpResult written(File file) {
            return new DumpResult(file, null);
        }

        static DumpResult failed(Exception exception) {
            String message = exception.getMessage();
            return new DumpResult(null, message == null ? exception.getClass().getSimpleName() : message);
        }
    }
}
