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
package io.micronaut.python.compiler;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.version.VersionUtils;
import io.micronaut.python.processing.model.ScriptDef;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Plans and records an incremental {@link PyronautCompiler} disk compilation.
 */
@Internal
final class IncrementalCompilation {
    private static final int MAX_GLOBAL_FILE_DIGESTS = 8192;
    private static final Map<Path, FileDigest> GLOBAL_FILE_DIGESTS = new ConcurrentHashMap<>();
    private static final String STATE_FILE = "state.properties";
    private static final String STATE_VERSION = "9";
    private static final String SOURCE_PREFIX = "source.";
    private static final String JAVA_EXTENSION = ".java";
    private static final String CLASS_EXTENSION = ".class";
    private static final String VFS_SOURCE_PREFIX = "META-INF/GRAALPY-VFS/micronaut-application/src/";
    private static final String VFS_ROOT = "META-INF/GRAALPY-VFS/micronaut-application";
    // the name prefix of the provider of functional interfaces Python processing generates (see
    // io.micronaut.python.processing.PythonFunctionalInterfaceProviderGenerator)
    private static final String FUNCTIONAL_INTERFACE_PROVIDER_PREFIX = "$PythonFunctionalInterfaces$";
    private static final String PYTHON_INIT_MODULE_SUFFIX = ".__init__";
    // a Java identifier, non-ASCII letters included (\w in a pattern is ASCII only)
    private static final String JAVA_IDENTIFIER = "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*";
    // the characters of a Python identifier after the first (PEP 3131: XID_Continue, approximated by its categories)
    private static final String PYTHON_IDENTIFIER_PART = "\\p{L}\\p{Nl}\\p{Mn}\\p{Mc}\\p{Nd}\\p{Pc}";
    // a Python identifier (PEP 3131), so a class or module named with non-ASCII letters is seen like the processor sees it
    private static final String PYTHON_IDENTIFIER = "[\\p{L}\\p{Nl}_][" + PYTHON_IDENTIFIER_PART + "]*";
    private static final Pattern JAVA_PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([\\p{javaJavaIdentifierPart}.]+)\\s*;");
    private static final Pattern JAVA_TYPE = Pattern.compile("\\b(?:class|interface|record|enum|@interface)\\s+(" + JAVA_IDENTIFIER + ")");
    private static final Pattern PYTHON_TYPE = Pattern.compile("(?m)^\\s*class\\s+(" + PYTHON_IDENTIFIER + ")");
    private static final Pattern PYTHON_TOP_LEVEL_TYPE = Pattern.compile("(?m)^class\\s+(" + PYTHON_IDENTIFIER + ")");
    // a public name declared with a type annotation: the processor keeps only typed script attributes
    private static final Pattern PYTHON_PUBLIC_DECLARATION = Pattern.compile("(?!_)" + PYTHON_IDENTIFIER + "\\s*:");
    // a call statement, which may be a module annotation (Controller("/x"))
    // possessive: an identifier never gives characters back to the dots and spaces that follow it, and this
    // keeps the repetition from backtracking (and from growing the stack) on a long dotted name
    private static final String PYTHON_IDENTIFIER_POSSESSIVE = "[\\p{L}\\p{Nl}_][" + PYTHON_IDENTIFIER_PART + "]*+";
    private static final Pattern PYTHON_CALL_STATEMENT = Pattern.compile(
        PYTHON_IDENTIFIER_POSSESSIVE + "(?:\\s*+\\.\\s*+" + PYTHON_IDENTIFIER_POSSESSIVE + ")*+\\s*+\\("
    );
    // the header of a compound statement
    private static final Pattern PYTHON_BLOCK_KEYWORD = Pattern.compile(
        "(?:async\\s+)?(?:def|class|if|elif|else|for|while|with|try|except|finally)\\b"
    );
    // match and case are soft keywords, so "match = ..." is an assignment, not the header of a block
    private static final Pattern PYTHON_SOFT_BLOCK_KEYWORD = Pattern.compile("(?:match|case)\\b(?!\\s*[=:.,)\\]])(?=.*:$)");
    private static final Pattern IDENTIFIER = Pattern.compile(JAVA_IDENTIFIER);
    private static final Pattern IMPORT_ALIAS = Pattern.compile("\\s+as\\s+");
    private static final Pattern PYTHON_STAR_IMPORT = Pattern.compile("(?m)^\\s*(?:[^\\n]*:\\s*)?from\\b[^\\n]*\\bimport\\s*\\*");
    private static final Pattern PYTHON_DECLARATION = Pattern.compile(PYTHON_IDENTIFIER + "\\s*(?::|=(?!=))");
    private static final Pattern DYNAMIC_PYTHON_REFERENCE = Pattern.compile(
        "\\b(?:__import__|import_module|globals|locals)\\s*\\(|@\\s*Mixin\\b"
    );
    // getattr only reaches another source when its target is an imported module; on any other
    // object it is ordinary attribute access and must not force every Python source through the
    // processor again.
    private static final Pattern PYTHON_GETATTR = Pattern.compile("\\bgetattr\\s*\\(\\s*(" + PYTHON_IDENTIFIER + ")");
    // an import may follow the colon of a compound statement on its line ("try: import a")
    private static final Pattern PYTHON_IMPORT_STATEMENT = Pattern.compile("(?m)^\\s*(?:[^\\n]*:\\s*)?import\\s+([^\\n#]+)");
    // the module, which needs no space beside a dot and may hold some ("from.a import b", "from . a import(b)"), and
    // the imported names, on one line or spread over lines inside parentheses
    private static final Pattern PYTHON_FROM_IMPORT = Pattern.compile("(?m)^\\s*(?:[^\\n]*:\\s*)?from\\b\\s*(\\S[^\\n]*?)\\s*(?<!\\w)import\\b\\s*(?:\\(([^)]*)\\)|([^\\n]+))");
    private static final Pattern PYTHON_DEFINITION = Pattern.compile("(?:async\\s+def|def|class)\\s+(" + PYTHON_IDENTIFIER + ")");

    private final Path javaRoot;
    private final List<Path> pythonRoots;
    private final String pythonCode;
    private final String packageName;
    private final String applicationClass;
    private final Path targetDirectory;
    private final Path cacheDirectory;
    private final List<File> classpath;
    private final List<File> bootclasspath;
    private final List<File> annotationProcessorPath;
    private final List<String> compilerOptions;
    private final boolean compilePythonBytecode;
    private final List<String> processorTypes;
    private final PythonIncrementalMode pythonIncrementalMode;
    private final String globalFingerprint;

    @SuppressWarnings({"checkstyle:ParameterNumber", "java:S107"})
    IncrementalCompilation(String javaSrc,
                           String pythonSrc,
                           String pythonCode,
                           String packageName,
                           String applicationClass,
                           File targetDirectory,
                           File cacheDirectory,
                           List<File> classpath,
                           List<File> bootclasspath,
                           List<File> annotationProcessorPath,
                           List<String> compilerOptions,
                           boolean compilePythonBytecode,
                           Collection<?> annotationProcessors,
                           Collection<?> pythonSourceVisitors,
                           PythonIncrementalMode pythonIncrementalMode) {
        this.javaRoot = normalizeNullable(javaSrc);
        this.pythonRoots = parseRoots(pythonSrc);
        this.pythonCode = pythonCode;
        this.packageName = packageName;
        this.applicationClass = applicationClass;
        this.targetDirectory = targetDirectory.toPath().toAbsolutePath().normalize();
        this.cacheDirectory = cacheDirectory.toPath().toAbsolutePath().normalize();
        this.classpath = copy(classpath);
        this.bootclasspath = copy(bootclasspath);
        this.annotationProcessorPath = copy(annotationProcessorPath);
        this.compilerOptions = compilerOptions == null ? List.of() : List.copyOf(compilerOptions);
        this.compilePythonBytecode = compilePythonBytecode;
        this.pythonIncrementalMode = pythonIncrementalMode;
        this.processorTypes = Stream.concat(annotationProcessors.stream(), pythonSourceVisitors.stream())
            .map(value -> value.getClass().getName())
            .sorted()
            .toList();
        validateDirectories();
        this.globalFingerprint = fingerprintGlobalInputs();
    }

    Plan plan(Set<String> detectedAggregatingInputs) {
        Map<String, ScannedSource> scannedSources = scanSources();
        Map<String, SourceState> currentSources = createSourceStates(scannedSources);
        Set<String> currentAggregatingInputs = detectedAggregatingInputs.stream()
            .filter(currentSources::containsKey)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
        boolean hasAggregatingProcessors = !currentAggregatingInputs.isEmpty();
        State previous = readState();
        if (previous == null
            || !globalFingerprint.equals(previous.globalFingerprint())
            || !previous.processorCompatible()
            || hasMissingOutputs(previous)) {
            return new Plan(
                false,
                true,
                Set.copyOf(currentSources.keySet()),
                Set.copyOf(currentSources.keySet()),
                currentSources,
                previous,
                hasAggregatingProcessors,
                currentAggregatingInputs,
                hasAggregatingProcessors
            );
        }

        Set<String> changed = changedSources(previous.sources(), currentSources);
        if (changed.isEmpty()) {
            return new Plan(
                true,
                false,
                Set.of(),
                Set.of(),
                currentSources,
                previous,
                false,
                currentAggregatingInputs,
                hasAggregatingProcessors
            );
        }

        Set<String> affected = affectedSources(
            changed,
            previous.sources(),
            currentSources,
            pythonIncrementalMode
        );
        if ((pythonIncrementalMode == PythonIncrementalMode.CONSERVATIVE
            && requiresConservativePythonProcessing(affected, scannedSources))
            || containsDeletedPythonSource(affected, currentSources, previous.sources())) {
            currentSources.values().stream()
                .filter(source -> source.language() == Language.PYTHON)
                .map(SourceState::key)
                .forEach(affected::add);
        }
        addPythonPackageInitializers(affected, currentSources);
        Set<String> isolatingAffected = Set.copyOf(affected);
        Set<String> aggregationTriggers = new LinkedHashSet<>(previous.aggregatingInputs());
        aggregationTriggers.addAll(currentAggregatingInputs);
        boolean aggregating = affected.stream().anyMatch(aggregationTriggers::contains)
            || pythonSharedInputsChanged(changed, previous.sources(), currentSources);
        if (aggregating) {
            affected.addAll(currentAggregatingInputs);
        }
        addApplicationSourceWhenPythonChanges(affected, isolatingAffected, currentSources, previous.sources());
        return new Plan(
            false,
            false,
            Set.copyOf(affected),
            isolatingAffected,
            currentSources,
            previous,
            aggregating,
            currentAggregatingInputs,
            hasAggregatingProcessors
        );
    }

    /**
     * Performs the inexpensive portion of planning. Aggregating processor
     * discovery is deliberately deferred until a change has been detected.
     *
     * @return the current incremental plan
     */
    Plan plan() {
        return plan(Set.of());
    }

    Plan plan(boolean hasAggregatingProcessors) {
        Map<String, ScannedSource> scannedSources = scanSources();
        return plan(hasAggregatingProcessors ? scannedSources.keySet() : Set.of());
    }

    void prepareOutput(Plan plan) {
        try {
            if (plan.fullRebuild()) {
                deleteTree(targetDirectory);
                Files.createDirectories(targetDirectory);
                return;
            }
            State previous = plan.previous();
            if (previous == null) {
                Files.createDirectories(targetDirectory);
                return;
            }
            Set<String> outputs = new LinkedHashSet<>();
            for (String source : plan.isolatingAffectedSources()) {
                SourceState sourceState = previous.sources().get(source);
                if (sourceState != null) {
                    outputs.addAll(sourceState.outputs());
                }
            }
            if (plan.aggregating()) {
                outputs.addAll(previous.aggregatingOutputs());
                outputs.removeAll(previous.pythonAggregatingOutputs());
            }
            for (String output : outputs) {
                deleteManagedOutput(output);
            }
            Files.createDirectories(targetDirectory);
        } catch (IOException e) {
            throw new PyronautCompilerException("Failed to prepare incremental compilation output: " + e.getMessage());
        }
    }

    void complete(Plan plan, IncrementalCompilationTrace compilationTrace) {
        try {
            rebuildPythonFilesList();
            Map<String, SourceState> enrichedSources = mergeCompilationTrace(plan, compilationTrace);
            Set<String> outputFiles = listOutputs();
            Map<String, SourceState> sources = assignOutputs(
                enrichedSources,
                outputFiles,
                compilationTrace.outputs(),
                compilationTrace.aggregatingOutputs(),
                compilationTrace.pythonProcessorOutputs(),
                compilationTrace.contractViolatingOutputs()
            );
            Set<String> assigned = new HashSet<>();
            sources.values().forEach(source -> assigned.addAll(source.outputs()));
            Set<String> aggregatingOutputs = new LinkedHashSet<>(compilationTrace.aggregatingOutputs());
            if (!plan.aggregating() && plan.previous() != null) {
                aggregatingOutputs.addAll(plan.previous().aggregatingOutputs());
            }
            aggregatingOutputs.retainAll(outputFiles);
            Set<String> pythonAggregatingOutputs = new LinkedHashSet<>(
                compilationTrace.pythonProcessorOutputs()
            );
            pythonAggregatingOutputs.addAll(functionalInterfaceProviderOutputs(
                compilationTrace.pythonProcessorOutputs(),
                outputFiles
            ));
            pythonAggregatingOutputs.removeAll(assigned);
            if (!runsPythonProcessing(plan) && plan.previous() != null) {
                pythonAggregatingOutputs.addAll(plan.previous().pythonAggregatingOutputs());
            } else if (plan.previous() != null) {
                Set<String> declaredPythonOutputs = compilationTrace.pythonProcessorOutputs();
                plan.previous().pythonAggregatingOutputs().stream()
                    .filter(output -> isBytecodeForDeclaredPythonOutput(output, declaredPythonOutputs)
                        || !plan.aggregating())
                    .forEach(pythonAggregatingOutputs::add);
                Set<String> stalePythonOutputs = new LinkedHashSet<>(
                    plan.previous().pythonAggregatingOutputs()
                );
                stalePythonOutputs.removeAll(pythonAggregatingOutputs);
                for (String staleOutput : stalePythonOutputs) {
                    deleteManagedOutput(staleOutput);
                }
                // the list above still names them, and the virtual file system fails on an entry whose file is gone
                rebuildPythonFilesList();
                outputFiles = listOutputs();
            }
            pythonAggregatingOutputs.retainAll(outputFiles);
            Set<String> sharedOutputs = new LinkedHashSet<>(outputFiles);
            sharedOutputs.removeAll(assigned);
            sharedOutputs.removeAll(aggregatingOutputs);
            sharedOutputs.removeAll(pythonAggregatingOutputs);
            Set<String> aggregatingInputs = plan.aggregatingInputs();
            if ((plan.fullRebuild() || plan.aggregating())
                && !compilationTrace.aggregatingInputs().isEmpty()) {
                aggregatingInputs = compilationTrace.aggregatingInputs();
            } else if (!plan.aggregating() && plan.previous() != null) {
                aggregatingInputs = plan.previous().aggregatingInputs();
            }
            if (aggregatingInputs.isEmpty() && !compilationTrace.aggregatingOutputs().isEmpty()) {
                aggregatingInputs = Set.copyOf(sources.keySet());
            }
            boolean detectedAggregation = !aggregatingInputs.isEmpty()
                || !compilationTrace.aggregatingOutputs().isEmpty();
            boolean processorCompatible = compilationTrace.processorCompatible()
                && compilationTrace.contractViolatingOutputs().isEmpty()
                && sharedOutputs.stream().allMatch(this::isKnownCompilerSharedOutput);
            writeState(new State(
                globalFingerprint,
                sources,
                aggregatingInputs,
                Set.copyOf(aggregatingOutputs),
                Set.copyOf(pythonAggregatingOutputs),
                Set.copyOf(sharedOutputs),
                detectedAggregation,
                processorCompatible
            ));
        } catch (IOException e) {
            invalidate();
            throw new PyronautCompilerException("Failed to record incremental compilation state: " + e.getMessage());
        }
    }

    private static Map<String, SourceState> mergeCompilationTrace(Plan plan,
                                                                  IncrementalCompilationTrace compilationTrace) {
        Map<String, SourceState> result = new LinkedHashMap<>();
        Map<String, Set<String>> emittedPythonTypes = emittedPythonTypes(compilationTrace.pythonTypeSources());
        for (SourceState source : plan.currentSources().values()) {
            Set<String> dependencies = new LinkedHashSet<>(source.dependencies());
            Set<String> types = new LinkedHashSet<>(source.types());
            SourceState previous = plan.previous() == null ? null : plan.previous().sources().get(source.key());
            boolean unchanged = previous != null && previous.hash().equals(source.hash());
            if (compilationTrace.analyzedSources().contains(source.key())) {
                dependencies.addAll(compilationTrace.dependencies().getOrDefault(source.key(), Set.of()));
                types.addAll(compilationTrace.declaredTypes().getOrDefault(source.key(), Set.of()));
            } else if (unchanged) {
                dependencies.addAll(previous.dependencies());
                types.addAll(previous.types());
            }
            if (source.language() == Language.PYTHON) {
                // the types of an unchanged source were settled by the processing that recorded them
                types = pythonSourceTypes(
                    source.key(),
                    unchanged ? previous.types() : source.types(),
                    emittedPythonTypes,
                    compilationTrace.pythonTypeSources().keySet()
                );
            }
            result.put(source.key(), new SourceState(
                source.key(),
                source.language(),
                source.relativePath(),
                source.hash(),
                source.pythonSharedFingerprint(),
                Set.copyOf(dependencies),
                Set.of(),
                Set.copyOf(types)
            ));
        }
        return result;
    }

    /**
     * The Java types Python processing generated, by the key of the source each is built from.
     */
    private static Map<String, Set<String>> emittedPythonTypes(Map<String, String> pythonTypeSources) {
        Map<String, Set<String>> emitted = new HashMap<>();
        pythonTypeSources.forEach((type, source) ->
            emitted.computeIfAbsent(pythonSourceKey(source), ignored -> new LinkedHashSet<>()).add(type));
        return emitted;
    }

    /**
     * The types of a Python source. The processing knows which source each generated type is built from, and that
     * is the source the class files of the type belong to: a type the text scan of the source predicts but the
     * processing builds from another source ({@code WidgetModule}, predicted for a {@code widget.py} defining
     * {@code Widget} but generated for {@code widget_module.py}) is dropped, and a type the processing builds from
     * the source is added. The scan remains the prediction for the types the processing did not report, such as
     * those of a compilation that did not run it.
     *
     * @param sourceKey The source
     * @param predictedTypes The types the scan, or the state of an unchanged source, records for it
     * @param emittedTypes The types the processing generated, by source
     * @param emittedTypeNames The names of all the types the processing generated
     * @return The types of the source
     */
    private static Set<String> pythonSourceTypes(String sourceKey,
                                                 Set<String> predictedTypes,
                                                 Map<String, Set<String>> emittedTypes,
                                                 Set<String> emittedTypeNames) {
        Set<String> emitted = emittedTypes.getOrDefault(sourceKey, Set.of());
        Set<String> types = new LinkedHashSet<>(predictedTypes);
        types.removeIf(type -> emittedTypeNames.contains(type) && !emitted.contains(type));
        types.addAll(emitted);
        return types;
    }

    private static String pythonSourceKey(String path) {
        Path source;
        try {
            source = Path.of(path);
        } catch (java.nio.file.InvalidPathException e) {
            // not a file system path, so it cannot be the key of a scanned source either
            return path;
        }
        try {
            return normalizeSourcePath(source).toString();
        } catch (IOException e) {
            return source.toAbsolutePath().normalize().toString();
        }
    }

    void invalidate() {
        try {
            Files.deleteIfExists(cacheDirectory.resolve(STATE_FILE));
        } catch (IOException ignored) {
            // A missing or unreadable state file causes a full rebuild on the next invocation.
        }
    }

    private boolean runsPythonProcessing(Plan plan) {
        if (plan.runsPythonProcessing() || applicationClass == null) {
            return plan.runsPythonProcessing();
        }
        return plan.affectedSources().stream()
            .map(plan.currentSources()::get)
            .filter(source -> source != null && source.language() == Language.JAVA)
            .anyMatch(source -> source.types().contains(applicationClass));
    }

    private void addApplicationSourceWhenPythonChanges(Set<String> affected,
                                                       Set<String> isolatingAffected,
                                                       Map<String, SourceState> currentSources,
                                                       Map<String, SourceState> previousSources) {
        boolean pythonChanged = isolatingAffected.stream()
            .map(key -> {
                SourceState source = currentSources.get(key);
                return source == null ? previousSources.get(key) : source;
            })
            .anyMatch(source -> source != null && source.language() == Language.PYTHON);
        if (!pythonChanged || applicationClass == null || applicationClass.isBlank()) {
            return;
        }
        currentSources.values().stream()
            .filter(source -> source.language() == Language.JAVA)
            .filter(source -> source.types().contains(applicationClass))
            .map(SourceState::key)
            .forEach(affected::add);
    }

    private static boolean requiresConservativePythonProcessing(Set<String> affected,
                                                                Map<String, ScannedSource> scannedSources) {
        boolean affectsPython = affected.stream()
            .map(scannedSources::get)
            .filter(java.util.Objects::nonNull)
            .anyMatch(source -> source.state().language() == Language.PYTHON);
        if (!affectsPython) {
            return false;
        }
        PythonModules pythonModules = new PythonModules(scannedSources.values());
        return scannedSources.values().stream()
            .filter(source -> source.state().language() == Language.PYTHON)
            .anyMatch(source -> hasDynamicOrUnresolvedPythonRelationship(source, pythonModules));
    }

    /**
     * Whether the Python sources, by their paths under the source root, hold a relationship that the static analysis
     * cannot prove isolated, so that a change to any of them reprocesses them all.
     *
     * @param sources The contents of the sources by their relative paths
     * @return Whether one of them holds such a relationship
     */
    static boolean hasDynamicOrUnresolvedPythonRelationship(Map<String, String> sources) {
        List<ScannedSource> scanned = sources.entrySet().stream()
            .map(source -> new ScannedSource(new SourceState(
                source.getKey(), Language.PYTHON, source.getKey(), "", "", Set.of(), Set.of(), pythonTypes(source.getValue(), source.getKey())
            ), source.getValue()))
            .toList();
        PythonModules pythonModules = new PythonModules(scanned);
        return scanned.stream().anyMatch(source -> hasDynamicOrUnresolvedPythonRelationship(source, pythonModules));
    }

    private static boolean hasDynamicOrUnresolvedPythonRelationship(ScannedSource source,
                                                                    PythonModules pythonModules) {
        if (DYNAMIC_PYTHON_REFERENCE.matcher(source.content()).find()
            || PYTHON_STAR_IMPORT.matcher(logicalStatements(source.content())).find()
            || readsAttributesOfImportedModule(source.content())
            || hasUnresolvedRelativeImport(source, pythonModules)) {
            return true;
        }
        for (String module : pythonImports(source.content())) {
            if (!module.startsWith(".")) {
                int separator = module.indexOf('.');
                String topLevelModule = separator == -1 ? module : module.substring(0, separator);
                if (pythonModules.isModuleOrPackage(topLevelModule) && !pythonModules.isModule(module)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a relative import names what the sources do not show: a module or package that is not among them, a
     * parent beyond the top-level package, which fails at run time, or a name that is neither a submodule nor
     * something the module binds. What they do show relates the importer through {@link #createSourceStates}.
     */
    private static boolean hasUnresolvedRelativeImport(ScannedSource source, PythonModules pythonModules) {
        String relativePath = source.state().relativePath();
        Matcher fromImports = PYTHON_FROM_IMPORT.matcher(logicalStatements(source.content()));
        while (fromImports.find()) {
            String module = fromImportModule(fromImports);
            if (module.startsWith(".")) {
                String resolved = resolveRelativePythonModule(relativePath, module);
                if (parentCount(module) > relativePath.chars().filter(c -> c == '/').count()
                    || !pythonModules.isModuleOrPackage(resolved)) {
                    return true;
                }
                for (String name : fromImportNames(fromImports)) {
                    if (!pythonModules.providesName(resolved, name)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * The names a module binds outside the bodies of its functions and classes, those it binds conditionally included.
     * A name bound in a way this does not read, such as by unpacking, only keeps every Python source being reprocessed.
     */
    private static Set<String> pythonModuleBindings(String content) {
        Set<String> names = new HashSet<>();
        StringBuilder moduleLevel = new StringBuilder();
        int bodyOf = -1;
        int bracketDepth = 0;
        for (String line : logicalStatements(content).lines().toList()) {
            String statement = line.stripLeading();
            int indentation = line.length() - statement.length();
            boolean continuation = bracketDepth > 0;
            bracketDepth = Math.max(0, bracketDepth + bracketDelta(statement));
            // what a bracket spreads over lines may close at any indentation: it belongs to the statement it started in
            if (continuation) {
                if (bodyOf == -1) {
                    moduleLevel.append(line).append('\n');
                }
                continue;
            }
            if (statement.isEmpty() || (bodyOf != -1 && indentation > bodyOf)) {
                continue;
            }
            bodyOf = -1;
            Matcher definition = PYTHON_DEFINITION.matcher(statement);
            if (definition.lookingAt()) {
                names.add(definition.group(1));
                bodyOf = indentation;
                continue;
            }
            if (PYTHON_DECLARATION.matcher(statement).lookingAt()) {
                Matcher name = IDENTIFIER.matcher(statement);
                if (name.lookingAt()) {
                    names.add(name.group());
                }
            }
            moduleLevel.append(line).append('\n');
        }
        names.addAll(importBoundNames(moduleLevel.toString()));
        return names;
    }

    /**
     * Whether a {@code getattr} call targets a name bound by an import: the attribute it reads may
     * then be a declaration of another source that the identifier scan cannot see.
     */
    private static boolean readsAttributesOfImportedModule(String content) {
        Matcher getattr = PYTHON_GETATTR.matcher(content);
        if (!getattr.find()) {
            return false;
        }
        Set<String> importedNames = importBoundNames(content);
        do {
            if (importedNames.contains(getattr.group(1))) {
                return true;
            }
        } while (getattr.find());
        return false;
    }

    /**
     * The names a source's import statements bind.
     */
    private static Set<String> importBoundNames(String content) {
        Set<String> importedNames = new LinkedHashSet<>();
        // "import a.b, c as d" binds a and d
        for (String[] clause : directImportClauses(content)) {
            importedNames.add(clause[1]);
        }
        Matcher fromImports = PYTHON_FROM_IMPORT.matcher(logicalStatements(content));
        while (fromImports.find()) {
            for (String name : fromImportClauses(fromImports)) {
                String[] parts = IMPORT_ALIAS.split(name.trim());
                String bound = parts[parts.length - 1].trim();
                if (!bound.isEmpty()) {
                    importedNames.add(bound);
                }
            }
        }
        return importedNames;
    }

    /**
     * The source with explicit line continuations folded and every {@code ;}-separated statement on
     * a line of its own, so the line-anchored import patterns see each statement.
     */
    private static String logicalStatements(String content) {
        // one scan over the whole source, so a string literal spanning lines is one literal: its
        // contents are blanked (an import-looking line inside it is not an import), comments are
        // dropped, and a top-level ';' ends a statement like a newline does
        return new StatementScanner(content.replace("\\\r\n", " ").replace("\\\n", " ")).scan();
    }

    static Set<String> pythonImports(String content) {
        Set<String> modules = new LinkedHashSet<>();
        String statements = logicalStatements(content);
        Matcher fromImports = PYTHON_FROM_IMPORT.matcher(statements);
        while (fromImports.find()) {
            String module = fromImportModule(fromImports);
            modules.add(module);
            // "from pkg import beta" may name the submodule pkg.beta: a candidate the resolver keeps
            // only when such a module exists, otherwise the name is an attribute of the package
            for (String name : fromImportNames(fromImports)) {
                modules.add(module.endsWith(".") ? module + name : module + "." + name);
            }
        }
        // every clause of "import a.b, c as d" is a dependency, not only the first
        for (String[] clause : directImportClauses(content)) {
            modules.add(clause[0]);
        }
        return modules;
    }

    private static String fromImportModule(Matcher fromImport) {
        return fromImport.group(1).replaceAll("\\s", "");
    }

    private static String[] fromImportClauses(Matcher fromImport) {
        String imported = fromImport.group(2) != null ? fromImport.group(2) : fromImport.group(3);
        return imported.replaceAll("#[^\\n]*", "").split(",");
    }

    /**
     * The names a {@code from} import takes from its module, without their aliases.
     */
    private static List<String> fromImportNames(Matcher fromImport) {
        List<String> names = new ArrayList<>();
        for (String clause : fromImportClauses(fromImport)) {
            String name = IMPORT_ALIAS.split(clause.trim())[0].trim();
            if (!name.isEmpty() && name.matches("(?U)\\w+")) {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The clauses of the direct import statements: {@code {module, boundName}} pairs, with explicit
     * line continuations folded and a statement ending at a semicolon or a comment.
     */
    private static List<String[]> directImportClauses(String content) {
        List<String[]> clauses = new ArrayList<>();
        Matcher imports = PYTHON_IMPORT_STATEMENT.matcher(logicalStatements(content));
        while (imports.find()) {
            String statement = imports.group(1);
            for (String clause : statement.split(",")) {
                String[] parts = IMPORT_ALIAS.split(clause.trim());
                String module = parts[0].trim();
                if (module.isEmpty() || !module.matches("(?U)[\\w.]+")) {
                    continue;
                }
                String bound = parts.length > 1 ? parts[1].trim() : module;
                int separator = bound.indexOf('.');
                clauses.add(new String[] {module, separator == -1 ? bound : bound.substring(0, separator)});
            }
        }
        return clauses;
    }

    private static String resolveRelativePythonModule(String relativePath, String module) {
        String currentPackage = pythonPackage(relativePath);
        int parentCount = parentCount(module);
        String resolvedPackage = currentPackage;
        for (int i = 1; i < parentCount; i++) {
            int separator = resolvedPackage.lastIndexOf('.');
            resolvedPackage = separator == -1 ? "" : resolvedPackage.substring(0, separator);
        }
        String suffix = module.substring(parentCount);
        if (resolvedPackage.isEmpty()) {
            return suffix;
        }
        return suffix.isEmpty() ? resolvedPackage : resolvedPackage + '.' + suffix;
    }

    private static int parentCount(String module) {
        int parentCount = 0;
        while (parentCount < module.length() && module.charAt(parentCount) == '.') {
            parentCount++;
        }
        return parentCount;
    }

    private static boolean containsDeletedPythonSource(Set<String> affected,
                                                       Map<String, SourceState> currentSources,
                                                       Map<String, SourceState> previousSources) {
        return affected.stream()
            .filter(Predicate.not(currentSources::containsKey))
            .map(previousSources::get)
            .anyMatch(source -> source != null && source.language() == Language.PYTHON);
    }

    private static void addPythonPackageInitializers(Set<String> affected,
                                                     Map<String, SourceState> currentSources) {
        boolean affectsPython = affected.stream()
            .map(currentSources::get)
            .anyMatch(source -> source != null && source.language() == Language.PYTHON);
        if (!affectsPython) {
            return;
        }
        currentSources.values().stream()
            .filter(source -> source.language() == Language.PYTHON)
            .filter(source -> source.relativePath().endsWith("/__init__.py")
                || source.relativePath().equals("__init__.py"))
            .map(SourceState::key)
            .forEach(affected::add);
    }

    private static Set<String> changedSources(Map<String, SourceState> previous,
                                              Map<String, SourceState> current) {
        Set<String> changed = new LinkedHashSet<>();
        for (Map.Entry<String, SourceState> entry : current.entrySet()) {
            SourceState old = previous.get(entry.getKey());
            if (old == null || !old.hash().equals(entry.getValue().hash())) {
                changed.add(entry.getKey());
            }
        }
        for (String source : previous.keySet()) {
            if (!current.containsKey(source)) {
                changed.add(source);
            }
        }
        return changed;
    }

    private static boolean pythonSharedInputsChanged(Set<String> changed,
                                                     Map<String, SourceState> previous,
                                                     Map<String, SourceState> current) {
        for (String key : changed) {
            SourceState old = previous.get(key);
            SourceState replacement = current.get(key);
            SourceState source = replacement == null ? old : replacement;
            if (source != null
                && source.language() == Language.PYTHON
                && (old == null
                    || replacement == null
                    || !old.pythonSharedFingerprint().equals(replacement.pythonSharedFingerprint()))) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> affectedSources(Set<String> changed,
                                               Map<String, SourceState> previous,
                                               Map<String, SourceState> current,
                                               PythonIncrementalMode pythonIncrementalMode) {
        Map<String, Set<String>> dependents = new HashMap<>();
        Stream.concat(previous.values().stream(), current.values().stream()).forEach(source -> {
            for (String dependency : source.dependencies()) {
                dependents.computeIfAbsent(dependency, ignored -> new LinkedHashSet<>()).add(source.key());
            }
        });
        Set<String> affected = new LinkedHashSet<>(changed);
        ArrayDeque<String> queue = changed.stream()
            .filter(source -> propagatesToDependents(source, previous, current, pythonIncrementalMode))
            .collect(java.util.stream.Collectors.toCollection(ArrayDeque::new));
        while (!queue.isEmpty()) {
            String source = queue.removeFirst();
            for (String dependent : dependents.getOrDefault(source, Set.of())) {
                if (affected.add(dependent)) {
                    queue.addLast(dependent);
                }
            }
        }
        return affected;
    }

    private static boolean propagatesToDependents(String source,
                                                  Map<String, SourceState> previous,
                                                  Map<String, SourceState> current,
                                                  PythonIncrementalMode pythonIncrementalMode) {
        if (pythonIncrementalMode != PythonIncrementalMode.OPTIMISTIC) {
            return true;
        }
        SourceState old = previous.get(source);
        SourceState replacement = current.get(source);
        if (old == null || replacement == null || replacement.language() != Language.PYTHON) {
            return true;
        }
        return !old.pythonSharedFingerprint().equals(replacement.pythonSharedFingerprint());
    }

    private Map<String, ScannedSource> scanSources() {
        Map<String, ScannedSource> sources = new LinkedHashMap<>();
        if (javaRoot != null && Files.isDirectory(javaRoot)) {
            scanRoot(javaRoot, JAVA_EXTENSION, Language.JAVA, sources);
        }
        for (Path pythonRoot : pythonRoots) {
            if (Files.isDirectory(pythonRoot)) {
                scanRoot(pythonRoot, ".py", Language.PYTHON, sources);
            }
        }
        return sources;
    }

    private static void scanRoot(Path root,
                                 String extension,
                                 Language language,
                                 Map<String, ScannedSource> sources) {
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().endsWith(extension))
                .sorted()
                .forEach(path -> {
                    try {
                        Path normalized = normalizeSourcePath(path);
                        String content = Files.readString(normalized);
                        String relative = root.relativize(normalized).toString().replace(File.separatorChar, '/');
                        Set<String> types = language == Language.JAVA
                            ? javaTypes(content)
                            : pythonTypes(content, relative);
                        SourceState state = new SourceState(
                            normalized.toString(),
                            language,
                            relative,
                            hash(content.getBytes(StandardCharsets.UTF_8)),
                            language == Language.PYTHON ? pythonSharedFingerprint(content) : "",
                            Set.of(),
                            Set.of(),
                            types
                        );
                        sources.put(state.key(), new ScannedSource(state, content));
                    } catch (IOException e) {
                        throw new SourceScanException(e);
                    }
                });
        } catch (SourceScanException e) {
            throw new PyronautCompilerException("Failed to read source: " + e.getCause().getMessage());
        } catch (IOException e) {
            throw new PyronautCompilerException("Failed to scan source directory " + root + ": " + e.getMessage());
        }
    }

    private static Map<String, SourceState> createSourceStates(Map<String, ScannedSource> sources) {
        Map<String, Set<String>> typeOwners = new HashMap<>();
        Map<String, String> pythonModules = new HashMap<>();
        for (ScannedSource source : sources.values()) {
            for (String type : source.state().types()) {
                typeOwners.computeIfAbsent(type, ignored -> new LinkedHashSet<>()).add(source.state().key());
                int packageSeparator = type.lastIndexOf('.');
                String simpleName = packageSeparator == -1 ? type : type.substring(packageSeparator + 1);
                typeOwners.computeIfAbsent(simpleName, ignored -> new LinkedHashSet<>()).add(source.state().key());
            }
            if (source.state().language() == Language.PYTHON) {
                String module = pythonModule(source.state().relativePath());
                pythonModules.put(module, source.state().key());
            }
        }

        Map<String, SourceState> result = new LinkedHashMap<>();
        for (ScannedSource source : sources.values()) {
            Set<String> dependencies = new LinkedHashSet<>();
            Matcher identifiers = IDENTIFIER.matcher(source.content());
            while (identifiers.find()) {
                String identifier = identifiers.group();
                for (String owner : typeOwners.getOrDefault(identifier, Set.of())) {
                    if (!owner.equals(source.state().key())) {
                        dependencies.add(owner);
                    }
                }
            }
            if (source.state().language() == Language.PYTHON) {
                for (String importedModule : pythonImports(source.content())) {
                    String module = importedModule;
                    if (module.startsWith(".")) {
                        module = resolveRelativePythonModule(source.state().relativePath(), module);
                    }
                    String owner = pythonModules.get(module);
                    if (owner == null) {
                        owner = pythonModules.get(module + PYTHON_INIT_MODULE_SUFFIX);
                    }
                    if (owner != null && !owner.equals(source.state().key())) {
                        dependencies.add(owner);
                    }
                }
            }
            SourceState state = source.state();
            result.put(state.key(), new SourceState(
                state.key(),
                state.language(),
                state.relativePath(),
                state.hash(),
                state.pythonSharedFingerprint(),
                Set.copyOf(dependencies),
                Set.of(),
                state.types()
            ));
        }
        return result;
    }

    private static String pythonModule(String relativePath) {
        return relativePath.substring(0, relativePath.length() - ".py".length()).replace('/', '.');
    }

    private static String pythonSharedFingerprint(String content) {
        MessageDigest digest = digest();
        ArrayDeque<PythonScope> scopes = new ArrayDeque<>();
        boolean continuation = false;
        int bracketDepth = 0;
        for (String line : content.lines().toList()) {
            String stripped = line.stripLeading();
            if (continuation || (!stripped.isBlank() && !stripped.startsWith("#"))) {
                int indentation = line.length() - stripped.length();
                if (!continuation) {
                    while (!scopes.isEmpty() && indentation <= scopes.peek().indentation()) {
                        scopes.removeFirst();
                    }
                }
                boolean functionHeader = stripped.startsWith("def ") || stripped.startsWith("async def ");
                boolean classHeader = stripped.startsWith("class ");
                boolean insideFunction = scopes.stream().anyMatch(PythonScope::function);
                boolean sharedInput = continuation || (!insideFunction && (
                    stripped.startsWith("@")
                        || classHeader
                        || functionHeader
                        || stripped.startsWith("import ")
                        || stripped.startsWith("from ")
                        || PYTHON_DECLARATION.matcher(stripped).lookingAt()
                ));
                if (sharedInput) {
                    update(digest, stripped);
                    bracketDepth += bracketDelta(stripped);
                    continuation = bracketDepth > 0 || stripped.endsWith("\\");
                    if (!continuation) {
                        bracketDepth = 0;
                    }
                }
                if (classHeader || functionHeader) {
                    scopes.addFirst(new PythonScope(indentation, functionHeader));
                }
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static int bracketDelta(String line) {
        int delta = 0;
        for (int i = 0; i < line.length(); i++) {
            delta += switch (line.charAt(i)) {
                case '(', '[', '{' -> 1;
                case ')', ']', '}' -> -1;
                default -> 0;
            };
        }
        return delta;
    }

    private static Set<String> javaTypes(String content) {
        String packageName = "";
        Matcher packageMatcher = JAVA_PACKAGE.matcher(content);
        if (packageMatcher.find()) {
            packageName = packageMatcher.group(1);
        }
        Set<String> types = new LinkedHashSet<>();
        Matcher typeMatcher = JAVA_TYPE.matcher(content);
        while (typeMatcher.find()) {
            String type = typeMatcher.group(1);
            types.add(packageName.isEmpty() ? type : packageName + '.' + type);
        }
        return Set.copyOf(types);
    }

    /**
     * The types a Python source declares: its classes, and the Java class of the module itself.
     * The module's Java name depends on the module's top-level classes ({@link ScriptDef#toJavaClassName(String, Collection)}),
     * which are taken as the processor takes them: the {@code class} statements of the module body, the
     * statements at column 0 once string literals and comments are blanked by {@link #logicalStatements}. A
     * {@code class Widget:} line inside a docstring is not a class, and a class under {@code if TYPE_CHECKING:}
     * or {@code try:} is not one the processor generates either, so neither renames the module.
     * <p>The renamed {@code <Name>Module} type is recorded only when the module may generate a Java class of its
     * own ({@link #mayGenerateModuleClass}): a {@code widget.py} defining just {@code class Widget} has none, and
     * must not claim the {@code WidgetModule} class generated for a sibling {@code widget_module.py}.</p>
     * <p>This is a prediction made before compiling, for the dependencies between the sources. Once Python
     * processing has run, the types it reports generating from each source decide which source owns their class
     * files ({@link #pythonSourceTypes}), so a type predicted for the wrong source does not take the outputs of
     * the source that generates it.</p>
     *
     * @param content The source
     * @param relativePath The path of the source relative to its source root
     * @return The qualified names of the types
     */
    static Set<String> pythonTypes(String content, String relativePath) {
        String packageName = pythonPackage(relativePath);
        Set<String> types = new LinkedHashSet<>();
        Matcher matcher = PYTHON_TYPE.matcher(content);
        while (matcher.find()) {
            // Python reads identifiers in NFKC form (class Ｗidget defines Widget), the name the processor gives the class
            types.add(packageName + '.' + Normalizer.normalize(matcher.group(1), Normalizer.Form.NFKC));
        }
        String fileName = Path.of(relativePath).getFileName().toString();
        String scriptName = fileName.substring(0, fileName.length() - ".py".length());
        String statements = logicalStatements(content);
        Set<String> topLevelTypes = new LinkedHashSet<>();
        Matcher topLevelMatcher = PYTHON_TOP_LEVEL_TYPE.matcher(statements);
        while (topLevelMatcher.find()) {
            // Python reads identifiers in NFKC form, so the class name the processor reports is normalized
            topLevelTypes.add(Normalizer.normalize(topLevelMatcher.group(1), Normalizer.Form.NFKC));
        }
        // named like the processor names it: widget.py defining Widget is generated as WidgetModule
        String moduleType = ScriptDef.toJavaClassName(scriptName, topLevelTypes);
        if (moduleType.equals(ScriptDef.toJavaClassName(scriptName)) || mayGenerateModuleClass(statements)) {
            types.add(packageName + '.' + moduleType);
        }
        return Set.copyOf(types);
    }

    /**
     * Whether the processor may generate a Java class for the module, which it does when the module has
     * script attributes, script functions or module annotations (see {@code micronaut_processor.py}). A text
     * scan cannot resolve decorators, so it errs towards {@code true}: any decorated top-level function, any
     * public name declared with a type annotation ({@code LIMIT: int = 10}) in the module body or directly in
     * the body of a top-level function (the processor takes those as script attributes too), and any call
     * statement in the module body. An assignment without an annotation ({@code LIMIT = 10}) does not count,
     * as the processor drops untyped script attributes, and neither do names declared under {@code if},
     * {@code try}, {@code for} or {@code with}, in a class body, or in a method. A body on the line of its
     * header ({@code def make(): limit: int = 1}) is read as a statement of that block.
     * <p>The answer only predicts the types of the source before compiling: a decorator the processor does not
     * take as a script function (one defined in the module itself) still counts here, and the types the
     * processing reports generating decide the owner of the class files afterwards.</p>
     *
     * @param statements The source with string literals and comments blanked ({@link #logicalStatements})
     * @return {@code false} when the module certainly has no Java class of its own
     */
    static boolean mayGenerateModuleClass(String statements) {
        ModuleClassScan scan = new ModuleClassScan();
        int depth = 0;
        for (String line : statements.lines().toList()) {
            int lineDepth = depth;
            depth = Math.max(0, depth + bracketDelta(line));
            String stripped = line.strip();
            // continuation lines of a bracket, and the quotes left of a blanked string literal, are not statements
            boolean statement = lineDepth == 0 && !stripped.chars().allMatch(c -> c == '"' || c == '\'');
            if (statement && scan.generatesModuleMember(line.length() - line.stripLeading().length(), stripped)) {
                return true;
            }
        }
        return false;
    }

    private static String pythonPackage(String relativePath) {
        int separator = relativePath.lastIndexOf('/');
        if (separator == -1) {
            return "python";
        }
        return relativePath.substring(0, separator).replace('/', '.');
    }

    private Map<String, SourceState> assignOutputs(Map<String, SourceState> sources,
                                                   Set<String> outputs,
                                                   Map<String, Set<String>> trackedOutputs,
                                                   Set<String> trackedAggregatingOutputs,
                                                   Set<String> pythonProcessorOutputs,
                                                   Set<String> contractViolatingOutputs) {
        Map<String, Set<String>> assigned = new LinkedHashMap<>();
        sources.keySet().forEach(key -> assigned.put(key, new LinkedHashSet<>()));
        for (String output : outputs) {
            if (trackedAggregatingOutputs.contains(output)) {
                continue;
            }
            String owner = outputOwner(output, sources);
            if (owner != null) {
                assigned.get(owner).add(output);
            }
        }
        trackedOutputs.forEach((source, sourceOutputs) -> {
            Set<String> assignedOutputs = assigned.get(source);
            if (assignedOutputs != null) {
                sourceOutputs.stream()
                    .filter(outputs::contains)
                    .filter(Predicate.not(contractViolatingOutputs::contains))
                    .filter(Predicate.not(pythonProcessorOutputs::contains))
                    .filter(output -> !isAttributedToPythonSource(output, source, assigned, sources))
                    .forEach(assignedOutputs::add);
            }
        });
        Map<String, SourceState> result = new LinkedHashMap<>();
        sources.forEach((key, source) -> result.put(key, new SourceState(
            source.key(),
            source.language(),
            source.relativePath(),
            source.hash(),
            source.pythonSharedFingerprint(),
            source.dependencies(),
            Set.copyOf(assigned.get(key)),
            source.types()
        )));
        return result;
    }

    private static boolean isAttributedToPythonSource(String output,
                                                      String trackedSource,
                                                      Map<String, Set<String>> assigned,
                                                      Map<String, SourceState> sources) {
        SourceState tracked = sources.get(trackedSource);
        if (tracked == null || tracked.language() != Language.JAVA) {
            return false;
        }
        return assigned.entrySet().stream()
            .filter(entry -> !entry.getKey().equals(trackedSource))
            .filter(entry -> entry.getValue().contains(output))
            .map(entry -> sources.get(entry.getKey()))
            .anyMatch(source -> source != null && source.language() == Language.PYTHON);
    }

    private static String outputOwner(String output, Map<String, SourceState> sources) {
        if (output.startsWith(VFS_SOURCE_PREFIX)) {
            String relative = output.substring(VFS_SOURCE_PREFIX.length());
            for (SourceState source : sources.values()) {
                boolean isolatingPythonSource = source.language() == Language.PYTHON
                    && !source.relativePath().endsWith("/__init__.py")
                    && !source.relativePath().equals("__init__.py");
                if (isolatingPythonSource
                    && (relative.equals(source.relativePath()) || isPythonBytecode(relative, source.relativePath()))) {
                    return source.key();
                }
            }
            // Package initializers, launchers, indexes, and Java bridge modules are shared
            // Python runtime outputs and must not be attributed by their filename.
            return null;
        }
        String typePath = outputTypePath(output);
        if (typePath != null) {
            for (SourceState source : sources.values()) {
                for (String type : source.types()) {
                    if (typePath.equals(type.replace('.', '/'))) {
                        return source.key();
                    }
                }
            }
        }
        String fileName = Path.of(output).getFileName().toString();
        String owner = null;
        for (SourceState source : sources.values()) {
            if (matchesAnyType(fileName, source.types())) {
                if (owner != null && !owner.equals(source.key())) {
                    return null;
                }
                owner = source.key();
            }
        }
        return owner;
    }

    private static String outputTypePath(String output) {
        if (!output.endsWith(CLASS_EXTENSION)) {
            return null;
        }
        String typePath = output.substring(0, output.length() - CLASS_EXTENSION.length());
        int nestedType = typePath.indexOf('$');
        return nestedType == -1 ? typePath : typePath.substring(0, nestedType);
    }

    private boolean isKnownCompilerSharedOutput(String output) {
        String generatedApplicationPath = packageName.replace('.', '/') + "/PyronautMain";
        return output.startsWith(VFS_ROOT + '/')
            || output.startsWith(generatedApplicationPath)
            || isFunctionalInterfaceProviderOutput(output)
            || output.startsWith("META-INF/pyronaut/")
            || output.startsWith("META-INF/swagger/views/")
            || output.startsWith("META-INF/services/")
            || output.startsWith("META-INF/native-image/");
    }

    private static boolean isFunctionalInterfaceProviderOutput(String output) {
        String fileName = output.substring(output.lastIndexOf('/') + 1);
        return fileName.startsWith(FUNCTIONAL_INTERFACE_PROVIDER_PREFIX)
            || fileName.contains('.' + FUNCTIONAL_INTERFACE_PROVIDER_PREFIX);
    }

    /**
     * The outputs derived from the functional interface providers Python processing declared: the
     * classes javac compiles from them, and the bean definitions and bean references their
     * {@code @Singleton} produces. The provider has no origin among the sources (it is named by the
     * hash of all of their entries), so these are Python aggregating outputs: replaced, and the
     * ones of a provider no longer generated deleted, whenever Python processing writes the
     * shared outputs again.
     */
    private static Set<String> functionalInterfaceProviderOutputs(Set<String> declaredPythonOutputs,
                                                                  Set<String> outputFiles) {
        Set<String> providerPaths = declaredPythonOutputs.stream()
            .filter(output -> output.endsWith(JAVA_EXTENSION) && isFunctionalInterfaceProviderOutput(output))
            .map(output -> output.substring(0, output.length() - JAVA_EXTENSION.length()))
            .collect(java.util.stream.Collectors.toSet());
        if (providerPaths.isEmpty()) {
            return Set.of();
        }
        return outputFiles.stream()
            .filter(output -> providerPaths.stream().anyMatch(providerPath -> {
                if (output.endsWith(CLASS_EXTENSION)) {
                    return output.equals(providerPath + CLASS_EXTENSION) || output.startsWith(providerPath + '$');
                }
                String providerName = providerPath.replace('/', '.');
                String fileName = output.substring(output.lastIndexOf('/') + 1);
                return output.startsWith("META-INF/micronaut/")
                    && (fileName.equals(providerName) || fileName.startsWith(providerName + '$'));
            }))
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean isPythonBytecode(String output, String source) {
        int separator = source.lastIndexOf('/');
        String parent = separator == -1 ? "" : source.substring(0, separator + 1);
        String file = separator == -1 ? source : source.substring(separator + 1);
        String stem = file.substring(0, file.length() - ".py".length());
        return output.startsWith(parent + "__pycache__/" + stem + '.')
            && output.endsWith(".pyc");
    }

    private static boolean isBytecodeForDeclaredPythonOutput(String output,
                                                             Set<String> declaredPythonOutputs) {
        if (!output.startsWith(VFS_SOURCE_PREFIX) || !output.endsWith(".pyc")) {
            return false;
        }
        String relativeOutput = output.substring(VFS_SOURCE_PREFIX.length());
        return declaredPythonOutputs.stream()
            .filter(candidate -> candidate.startsWith(VFS_SOURCE_PREFIX) && candidate.endsWith(".py"))
            .map(candidate -> candidate.substring(VFS_SOURCE_PREFIX.length()))
            .anyMatch(source -> isPythonBytecode(relativeOutput, source));
    }

    private static boolean matchesAnyType(String fileName, Set<String> types) {
        for (String type : types) {
            int separator = type.lastIndexOf('.');
            String simpleName = separator == -1 ? type : type.substring(separator + 1);
            int index = fileName.indexOf(simpleName);
            while (index >= 0) {
                boolean before = index == 0 || isTypeBoundary(fileName.charAt(index - 1));
                int end = index + simpleName.length();
                boolean after = end == fileName.length()
                    || isTypeBoundary(fileName.charAt(end))
                    || fileName.startsWith("TargetTypeMapping", end);
                if (before && after) {
                    return true;
                }
                index = fileName.indexOf(simpleName, index + 1);
            }
        }
        return false;
    }

    private static boolean isTypeBoundary(char character) {
        return !Character.isLetterOrDigit(character) && character != '_';
    }

    private Set<String> listOutputs() throws IOException {
        if (!Files.isDirectory(targetDirectory)) {
            return Set.of();
        }
        try (Stream<Path> paths = Files.walk(targetDirectory)) {
            return paths.filter(Files::isRegularFile)
                .map(targetDirectory::relativize)
                .map(path -> path.toString().replace(File.separatorChar, '/'))
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        }
    }

    private boolean hasMissingOutputs(State state) {
        Set<String> expected = Stream.of(
                state.sources().values().stream().flatMap(source -> source.outputs().stream()),
                state.aggregatingOutputs().stream(),
                state.pythonAggregatingOutputs().stream(),
                state.sharedOutputs().stream()
            )
            .flatMap(Stream::sequential)
            .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (expected.isEmpty() || !Files.isDirectory(targetDirectory)) {
            return !expected.isEmpty();
        }
        try (Stream<Path> paths = Files.walk(targetDirectory)) {
            paths.filter(Files::isRegularFile)
                .map(targetDirectory::relativize)
                .map(path -> path.toString().replace(File.separatorChar, '/'))
                .forEach(expected::remove);
            return !expected.isEmpty();
        } catch (IOException e) {
            return true;
        }
    }

    private void rebuildPythonFilesList() throws IOException {
        Path vfsRoot = targetDirectory.resolve(VFS_ROOT);
        if (!Files.isDirectory(vfsRoot)) {
            return;
        }
        Path filesList = vfsRoot.resolve("fileslist.txt");
        List<String> entries;
        try (Stream<Path> paths = Files.walk(vfsRoot)) {
            entries = paths.filter(Files::isRegularFile)
                .filter(Predicate.not(filesList::equals))
                .map(targetDirectory::relativize)
                .map(path -> "/META-INF/" + path.toString().replace(File.separatorChar, '/')
                    .substring("META-INF/".length()))
                .sorted()
                .toList();
        }
        Files.createDirectories(filesList.getParent());
        String contents = entries.isEmpty() ? "" : String.join("\n", entries) + '\n';
        if (!Files.isRegularFile(filesList) || !Files.readString(filesList).equals(contents)) {
            Files.writeString(filesList, contents);
        }
    }

    private void deleteManagedOutput(String output) throws IOException {
        Path resolved = targetDirectory.resolve(output).normalize();
        if (!resolved.startsWith(targetDirectory)) {
            throw new IOException("Incremental state contains an output outside the target directory: " + output);
        }
        Files.deleteIfExists(resolved);
        Path parent = resolved.getParent();
        while (parent != null && !parent.equals(targetDirectory)) {
            try {
                Files.delete(parent);
            } catch (IOException e) {
                break;
            }
            parent = parent.getParent();
        }
    }

    private State readState() {
        Path stateFile = cacheDirectory.resolve(STATE_FILE);
        if (!Files.isRegularFile(stateFile)) {
            return null;
        }
        Properties properties = new Properties();
        try (InputStream input = Files.newInputStream(stateFile)) {
            properties.load(input);
            if (!STATE_VERSION.equals(properties.getProperty("version"))) {
                return null;
            }
            String fingerprint = properties.getProperty("global");
            if (fingerprint == null) {
                return null;
            }
            Map<String, SourceState> sources = new LinkedHashMap<>();
            for (String property : properties.stringPropertyNames()) {
                if (!property.startsWith(SOURCE_PREFIX) || !property.endsWith(".language")) {
                    continue;
                }
                String encodedKey = property.substring(SOURCE_PREFIX.length(), property.length() - ".language".length());
                String prefix = SOURCE_PREFIX + encodedKey + '.';
                String key = decode(encodedKey);
                SourceState state = new SourceState(
                    key,
                    Language.valueOf(properties.getProperty(prefix + "language")),
                    required(properties, prefix + "relative"),
                    required(properties, prefix + "hash"),
                    required(properties, prefix + "python.shared"),
                    decodeList(properties.getProperty(prefix + "dependencies", "")),
                    decodeList(properties.getProperty(prefix + "outputs", "")),
                    decodeList(properties.getProperty(prefix + "types", ""))
                );
                sources.put(key, state);
            }
            State state = new State(
                fingerprint,
                Map.copyOf(sources),
                decodeList(properties.getProperty("aggregating.inputs", "")),
                decodeList(properties.getProperty("aggregating.outputs", "")),
                decodeList(properties.getProperty("python.aggregating.outputs", "")),
                decodeList(properties.getProperty("shared.outputs", "")),
                Boolean.parseBoolean(properties.getProperty("aggregating.processors", "false")),
                Boolean.parseBoolean(properties.getProperty("processor.compatible", "true"))
            );
            return isValidState(state) ? state : null;
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isValidState(State state) {
        boolean validOutputs = Stream.of(
                state.sources().values().stream().flatMap(source -> source.outputs().stream()),
                state.aggregatingOutputs().stream(),
                state.pythonAggregatingOutputs().stream(),
                state.sharedOutputs().stream()
            )
            .flatMap(Stream::sequential)
            .allMatch(this::isManagedOutputPath);
        return validOutputs;
    }

    private boolean isManagedOutputPath(String output) {
        if (output == null || output.isBlank()) {
            return false;
        }
        try {
            Path path = Path.of(output);
            if (path.isAbsolute()) {
                return false;
            }
            Path resolved = targetDirectory.resolve(path).normalize();
            return !resolved.equals(targetDirectory) && resolved.startsWith(targetDirectory);
        } catch (Exception e) {
            return false;
        }
    }

    private void writeState(State state) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("version", STATE_VERSION);
        properties.setProperty("global", state.globalFingerprint());
        properties.setProperty("aggregating.inputs", encodeList(state.aggregatingInputs()));
        properties.setProperty("aggregating.outputs", encodeList(state.aggregatingOutputs()));
        properties.setProperty("python.aggregating.outputs", encodeList(state.pythonAggregatingOutputs()));
        properties.setProperty("shared.outputs", encodeList(state.sharedOutputs()));
        properties.setProperty("aggregating.processors", Boolean.toString(state.aggregatingProcessors()));
        properties.setProperty("processor.compatible", Boolean.toString(state.processorCompatible()));
        for (SourceState source : state.sources().values()) {
            String prefix = SOURCE_PREFIX + encode(source.key()) + '.';
            properties.setProperty(prefix + "language", source.language().name());
            properties.setProperty(prefix + "relative", source.relativePath());
            properties.setProperty(prefix + "hash", source.hash());
            properties.setProperty(prefix + "python.shared", source.pythonSharedFingerprint());
            properties.setProperty(prefix + "dependencies", encodeList(source.dependencies()));
            properties.setProperty(prefix + "outputs", encodeList(source.outputs()));
            properties.setProperty(prefix + "types", encodeList(source.types()));
        }
        Files.createDirectories(cacheDirectory);
        Path temporary = Files.createTempFile(cacheDirectory, "state-", ".tmp");
        try {
            try (OutputStream output = Files.newOutputStream(temporary)) {
                properties.store(output, "Pyronaut incremental compilation state");
            }
            try {
                Files.move(temporary, cacheDirectory.resolve(STATE_FILE),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, cacheDirectory.resolve(STATE_FILE),
                    StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private String fingerprintGlobalInputs() {
        MessageDigest digest = digest();
        update(digest, "state-version=" + STATE_VERSION);
        update(digest, "micronaut-version=" + VersionUtils.MICRONAUT_VERSION);
        update(digest, "java-root=" + javaRoot);
        pythonRoots.forEach(root -> update(digest, "python-root=" + root));
        update(digest, "target-directory=" + targetDirectory);
        update(digest, "python-code=" + pythonCode);
        update(digest, "package-name=" + packageName);
        update(digest, "application-class=" + applicationClass);
        update(digest, "python-bytecode=" + compilePythonBytecode);
        update(digest, "python-incremental-mode=" + pythonIncrementalMode);
        compilerOptions.forEach(option -> update(digest, "option=" + option));
        processorTypes.forEach(type -> update(digest, "processor=" + type));
        hashEntries(digest, "classpath", classpath);
        hashEntries(digest, "bootclasspath", bootclasspath);
        hashEntries(digest, "processor-path", annotationProcessorPath);
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void hashEntries(MessageDigest digest, String group, List<File> entries) {
        update(digest, group);
        for (File entry : entries) {
            Path path = entry.toPath().toAbsolutePath().normalize();
            update(digest, path.toString());
            if (!Files.exists(path)) {
                update(digest, "missing");
            } else if (Files.isRegularFile(path)) {
                updateFile(digest, path);
            } else if (Files.isDirectory(path)) {
                try (Stream<Path> paths = Files.walk(path)) {
                    paths.filter(Files::isRegularFile)
                        .sorted()
                        .forEach(file -> {
                            update(digest, path.relativize(file).toString());
                            updateFile(digest, file);
                        });
                } catch (IOException e) {
                    throw new PyronautCompilerException("Failed to fingerprint classpath directory " + path + ": " + e.getMessage());
                }
            }
        }
    }

    private static void updateFile(MessageDigest digest, Path file) {
        try {
            Path normalized = file.toAbsolutePath().normalize();
            long size = Files.size(normalized);
            long modified = Files.getLastModifiedTime(normalized).to(TimeUnit.NANOSECONDS);
            FileDigest cached = GLOBAL_FILE_DIGESTS.get(normalized);
            String value;
            if (cached != null && cached.size() == size && cached.modified() == modified) {
                value = cached.digest();
            } else {
                MessageDigest fileDigest = digest();
                fileDigest.update(Files.readAllBytes(normalized));
                value = HexFormat.of().formatHex(fileDigest.digest());
                if (GLOBAL_FILE_DIGESTS.size() >= MAX_GLOBAL_FILE_DIGESTS) {
                    GLOBAL_FILE_DIGESTS.clear();
                }
                GLOBAL_FILE_DIGESTS.put(normalized, new FileDigest(size, modified, value));
            }
            update(digest, value);
        } catch (IOException e) {
            throw new PyronautCompilerException("Failed to fingerprint " + file + ": " + e.getMessage());
        }
    }

    private void validateDirectories() {
        if (cacheDirectory.startsWith(targetDirectory) || targetDirectory.startsWith(cacheDirectory)) {
            throw new IllegalArgumentException(
                "incrementalCacheDirectory and targetDir must not contain one another"
            );
        }
    }

    private static List<Path> parseRoots(String roots) {
        if (roots == null || roots.isBlank()) {
            return List.of();
        }
        List<Path> result = new ArrayList<>();
        StringTokenizer tokenizer = new StringTokenizer(roots, ",");
        while (tokenizer.hasMoreTokens()) {
            result.add(normalizeRoot(Path.of(tokenizer.nextToken().trim())));
        }
        return List.copyOf(result);
    }

    private static Path normalizeNullable(String value) {
        return value == null || value.isBlank() ? null : normalizeRoot(Path.of(value));
    }

    private static Path normalizeRoot(Path path) {
        try {
            return path.toRealPath().normalize();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }

    private static Path normalizeSourcePath(Path path) throws IOException {
        return path.toRealPath().normalize();
    }

    private static List<File> copy(List<File> files) {
        return files == null ? List.of() : List.copyOf(files);
    }

    private static void deleteTree(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static String hash(byte[] content) {
        return HexFormat.of().formatHex(digest().digest(content));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static void update(MessageDigest digest, String value) {
        digest.update(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing property: " + key);
        }
        return value;
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decode(String value) {
        return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
    }

    private static String encodeList(Collection<String> values) {
        return values.stream().sorted().map(IncrementalCompilation::encode)
            .collect(java.util.stream.Collectors.joining(","));
    }

    private static Set<String> decodeList(String value) {
        if (value == null || value.isEmpty()) {
            return Set.of();
        }
        return Stream.of(value.split(","))
            .map(IncrementalCompilation::decode)
            .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    record Plan(boolean upToDate,
                boolean fullRebuild,
                Set<String> affectedSources,
                Set<String> isolatingAffectedSources,
                Map<String, SourceState> currentSources,
                State previous,
                boolean aggregating,
                Set<String> aggregatingInputs,
                boolean detectedAggregatingProcessors) {

        Set<Path> javaSources() {
            return affectedSources.stream()
                .map(currentSources::get)
                .filter(source -> source != null && source.language() == Language.JAVA)
                .map(SourceState::key)
                .map(Path::of)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        Set<String> pythonSources() {
            return isolatingAffectedSources.stream()
                .map(currentSources::get)
                .filter(source -> source != null && source.language() == Language.PYTHON)
                .map(SourceState::key)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        Set<String> currentPythonSources() {
            return currentSources.values().stream()
                .filter(source -> source.language() == Language.PYTHON)
                .map(SourceState::key)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        }

        boolean processesAllPythonSources() {
            long pythonSourceCount = currentSources.values().stream()
                .filter(source -> source.language() == Language.PYTHON)
                .count();
            return pythonSources().size() == pythonSourceCount;
        }

        boolean needsCompilation(boolean generatedApplicationClass) {
            return !javaSources().isEmpty() || (generatedApplicationClass && affectsPythonSources());
        }

        boolean affectsPythonSources() {
            if (!pythonSources().isEmpty()) {
                return true;
            }
            if (previous == null) {
                return false;
            }
            return isolatingAffectedSources.stream()
                .map(previous.sources()::get)
                .anyMatch(source -> source != null && source.language() == Language.PYTHON);
        }

        boolean runsPythonProcessing() {
            return fullRebuild()
                || affectsPythonSources()
                || aggregatingAffectsPythonSources();
        }

        boolean aggregatingAffectsPythonSources() {
            if (!aggregating()) {
                return false;
            }
            return aggregatingInputs.stream()
                .map(currentSources::get)
                .anyMatch(source -> source != null && source.language() == Language.PYTHON);
        }
    }

    private record State(String globalFingerprint,
                         Map<String, SourceState> sources,
                         Set<String> aggregatingInputs,
                         Set<String> aggregatingOutputs,
                         Set<String> pythonAggregatingOutputs,
                         Set<String> sharedOutputs,
                         boolean aggregatingProcessors,
                         boolean processorCompatible) {
    }

    private record SourceState(String key,
                               Language language,
                               String relativePath,
                               String hash,
                               String pythonSharedFingerprint,
                               Set<String> dependencies,
                               Set<String> outputs,
                               Set<String> types) {
    }

    private record FileDigest(long size, long modified, String digest) {
    }

    private record ScannedSource(SourceState state, String content) {
    }

    private record PythonScope(int indentation, boolean function) {
    }

    /**
     * The statements of a module seen in order by {@link #mayGenerateModuleClass}: the open blocks, and whether
     * the last statement was a decorator of the module body.
     */
    private static final class ModuleClassScan {
        // the open blocks: their indentation and whether each is a function
        private final ArrayDeque<PythonScope> blocks = new ArrayDeque<>();
        private boolean decorated;

        /**
         * Whether a statement may give the module a Java class of its own.
         *
         * @param indentation The indentation of the statement
         * @param statement The statement, stripped
         * @return {@code true} when it may
         */
        boolean generatesModuleMember(int indentation, String statement) {
            while (!blocks.isEmpty() && indentation <= blocks.peek().indentation()) {
                blocks.removeFirst();
            }
            if (statement.startsWith("@")) {
                decorated = blocks.isEmpty();
                return false;
            }
            if (isBlockHeader(statement)) {
                return blockHeader(indentation, statement);
            }
            decorated = false;
            return isModuleMember(statement);
        }

        private boolean blockHeader(int indentation, String header) {
            boolean function = isFunctionHeader(header);
            if (function && decorated && blocks.isEmpty()) {
                return true;
            }
            decorated = false;
            blocks.addFirst(new PythonScope(indentation, function));
            // a body on the line of its header (def make(): limit: int = 1) is a statement of the block just opened
            int end = headerEnd(header);
            String body = end == -1 ? "" : header.substring(end + 1).strip();
            return !body.isEmpty() && isModuleMember(body);
        }

        /**
         * Whether a simple statement of the current block is a member of the module's Java class: a public name
         * declared with a type annotation in the module body or in the body of a function, or a call statement
         * (which may be a module annotation) in the module body.
         */
        private boolean isModuleMember(String statement) {
            boolean moduleBody = blocks.isEmpty();
            boolean functionBody = !moduleBody && blocks.stream().allMatch(PythonScope::function);
            return ((moduleBody || functionBody) && PYTHON_PUBLIC_DECLARATION.matcher(statement).lookingAt())
                || (moduleBody && PYTHON_CALL_STATEMENT.matcher(statement).lookingAt());
        }

        private static boolean isBlockHeader(String statement) {
            return PYTHON_BLOCK_KEYWORD.matcher(statement).lookingAt() || PYTHON_SOFT_BLOCK_KEYWORD.matcher(statement).lookingAt();
        }

        private static boolean isFunctionHeader(String header) {
            return header.startsWith("def") || (header.startsWith("async") && header.substring("async".length()).strip().startsWith("def"));
        }

        /**
         * The index of the colon ending the header of a compound statement: the first colon outside brackets that is
         * not the walrus operator, or {@code -1}.
         *
         * @param header The header, with string literals blanked
         * @return The index of the colon
         */
        private static int headerEnd(String header) {
            int depth = 0;
            for (int i = 0; i < header.length(); i++) {
                char c = header.charAt(i);
                depth += switch (c) {
                    case '(', '[', '{' -> 1;
                    case ')', ']', '}' -> -1;
                    default -> 0;
                };
                boolean walrus = i + 1 < header.length() && header.charAt(i + 1) == '=';
                if (c == ':' && depth == 0 && !walrus) {
                    return i;
                }
            }
            return -1;
        }
    }

    /**
     * What an import can name among the Python sources of a compilation.
     */
    private static final class PythonModules {
        private final Map<String, ScannedSource> sources = new HashMap<>();
        private final Set<String> packages = new HashSet<>();
        private final Set<String> types = new HashSet<>();
        private final Map<String, Set<String>> bindings = new HashMap<>();

        PythonModules(Collection<ScannedSource> scannedSources) {
            for (ScannedSource source : scannedSources) {
                if (source.state().language() == Language.PYTHON) {
                    String module = pythonModule(source.state().relativePath());
                    sources.put(module, source);
                    types.addAll(source.state().types());
                    for (int separator = module.indexOf('.'); separator != -1; separator = module.indexOf('.', separator + 1)) {
                        packages.add(module.substring(0, separator));
                    }
                }
            }
        }

        boolean isModule(String name) {
            return sources.containsKey(name) || sources.containsKey(name + PYTHON_INIT_MODULE_SUFFIX);
        }

        boolean isModuleOrPackage(String name) {
            return isModule(name) || packages.contains(name);
        }

        /**
         * Whether {@code from module import name} finds the name: a submodule, a name the module binds, or, in a package
         * without a source initialiser, a class of one of its modules, which the initialiser the compiler generates
         * serves and the identifier scan of the importer relates to that module.
         */
        boolean providesName(String module, String name) {
            if (isModuleOrPackage(module + '.' + name)) {
                return true;
            }
            ScannedSource source = sources.containsKey(module) ? sources.get(module) : sources.get(module + PYTHON_INIT_MODULE_SUFFIX);
            if (source == null) {
                return types.contains(module + '.' + name);
            }
            return bindings.computeIfAbsent(source.state().key(), ignored -> pythonModuleBindings(source.content())).contains(name);
        }
    }

    private enum Language {
        JAVA,
        PYTHON
    }

    private static final class SourceScanException extends RuntimeException {
        private SourceScanException(IOException cause) {
            super(cause);
        }
    }

    /**
     * The scanner behind {@link #logicalStatements}: it walks the source once, tracking whether it
     * is inside a string literal, a comment or a bracket pair.
     */
    private static final class StatementScanner {
        private final String source;
        private final StringBuilder statements;
        private int position;
        private char quote;
        private boolean triple;
        private boolean comment;
        private int depth;

        StatementScanner(String source) {
            this.source = source;
            this.statements = new StringBuilder(source.length());
        }

        String scan() {
            while (position < source.length()) {
                char c = source.charAt(position++);
                if (quote != 0) {
                    insideString(c);
                } else if (comment) {
                    insideComment(c);
                } else {
                    code(c);
                }
            }
            return statements.toString();
        }

        private void insideString(char c) {
            if (c == '\\' && position < source.length()) {
                position++;
            } else if (c == quote && (!triple || source.startsWith(String.valueOf(quote).repeat(3), position - 1))) {
                if (triple) {
                    position += 2;
                }
                quote = 0;
                statements.append(c);
            } else if (c == '\n') {
                statements.append(c);
            }
        }

        private void insideComment(char c) {
            if (c == '\n') {
                comment = false;
                statements.append(c);
            }
        }

        private void code(char c) {
            switch (c) {
                case '#' -> comment = true;
                case '"', '\'' -> {
                    quote = c;
                    triple = source.startsWith(String.valueOf(c).repeat(3), position - 1);
                    if (triple) {
                        position += 2;
                    }
                    statements.append(c);
                }
                case '(', '[', '{' -> {
                    depth++;
                    statements.append(c);
                }
                case ')', ']', '}' -> {
                    depth = Math.max(0, depth - 1);
                    statements.append(c);
                }
                case ';' -> statements.append(depth == 0 ? '\n' : c);
                default -> statements.append(c);
            }
        }
    }
}
