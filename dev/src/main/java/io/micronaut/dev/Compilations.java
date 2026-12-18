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
package io.micronaut.dev;

import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.compile.CompilationRequest;
import io.micronaut.dev.compile.CompilationResult;
import io.micronaut.dev.compile.CompileDiagnostic;
import io.micronaut.dev.compile.CompileMode;
import io.micronaut.dev.compile.IncrementalMode;
import io.micronaut.dev.compile.OutputLock;
import io.micronaut.dev.compile.SiblingOutput;
import io.micronaut.dev.compile.SourceCompiler;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.compile.SourceRoot;
import io.micronaut.dev.manifest.DevManifest;
import io.micronaut.dev.manifest.DevMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a compilation of a language of a {@link DevRuntime}'s manifest reads: its roots and options, with those of the
 * languages it compiles jointly, and which languages the runtime compiles at all.
 */
@Internal
final class Compilations {

    // the runtime's logger: what is logged here is logged as the runtime's
    private static final Logger LOG = LoggerFactory.getLogger(DevRuntime.class);
    private static final int MAX_PROPAGATION_PASSES = 5;
    private static final int TRACE_FRAMES = 8;
    // a compilation of every source may have a warning for each of them
    private static final int MAX_WARNINGS = 20;

    private Compilations() {
    }

    /**
     * The roots a compilation of a language reads: its own, and for Kotlin the Java roots too, since kotlinc
     * resolves the Java sources of a mixed module and KSP processes them, and those of the languages it compiles
     * jointly; the index of a request takes only the roots of its own language as its sources.
     */
    static List<SourceRoot> compilationRoots(DevManifest manifest, SourceKind kind, Map<SourceKind, SourceKind> jointOwners) {
        List<SourceRoot> roots = new ArrayList<>(manifest.sourceRoots(kind));
        if (kind == SourceKind.KOTLIN) {
            roots.addAll(manifest.sourceRoots(SourceKind.JAVA));
        }
        jointOwners.forEach((joint, owner) -> {
            if (owner == kind) {
                roots.addAll(manifest.sourceRoots(joint));
            }
        });
        return roots;
    }

    /**
     * What a compilation of a language compiles against: the compile classpath, and for TypeScript the class outputs of
     * the other languages too. The TypeScript sources are compiled after those, against their classes, as a build
     * compiles them, and into an output of their own: one they share with another language is among the entries,
     * which the TypeScript compiler refuses. Where the siblings' sources compile into an output of their own, that
     * output comes first: it holds the classes of the siblings as they were edited, ahead of the siblings' own build
     * output, as every generation reads it.
     */
    static List<Path> compileClasspath(DevManifest manifest, SourceKind kind) {
        if (kind != SourceKind.TYPESCRIPT) {
            return manifest.compileClasspath();
        }
        List<Path> classpath = new ArrayList<>();
        SiblingOutput siblings = manifest.siblingOutput();
        if (siblings != null) {
            classpath.add(siblings.classes());
        }
        for (Path entry : manifest.compileClasspath()) {
            if (!classpath.contains(entry)) {
                classpath.add(entry);
            }
        }
        for (SourceKind other : SourceKind.values()) {
            if (other != kind && !manifest.sourceRoots(other).isEmpty()) {
                Path output = manifest.classOutput(other);
                if (!classpath.contains(output)) {
                    classpath.add(output);
                }
            }
        }
        return classpath;
    }

    /**
     * The options of a compilation of a language: its own, then those of each language it compiles jointly,
     * since one compiler run compiles them all. A language's options are kept whole, a flag with its value,
     * and are not repeated when they are the same as the owner's.
     */
    static List<String> compileOptions(DevManifest manifest, SourceKind kind, Map<SourceKind, SourceKind> jointOwners) {
        List<String> own = manifest.compileOptions(kind);
        List<String> options = new ArrayList<>(own);
        jointOwners.forEach((joint, owner) -> {
            List<String> jointOptions = manifest.compileOptions(joint);
            if (owner == kind && !jointOptions.equals(own)) {
                options.addAll(jointOptions);
            }
        });
        return options;
    }

    /**
     * The languages a compiler of another language compiles jointly (see {@link SourceCompiler#jointKinds()}):
     * those it names that have sources, are compiled in this JVM and share its class output.
     *
     * @param manifest The manifest
     * @param compilers The compilers by language
     * @return The owning language, by jointly compiled language
     */
    static Map<SourceKind, SourceKind> jointOwners(DevManifest manifest, Map<SourceKind, SourceCompiler> compilers) {
        Map<SourceKind, SourceKind> owners = new EnumMap<>(SourceKind.class);
        compilers.forEach((kind, compiler) -> {
            if (!embedded(manifest, kind)) {
                return;
            }
            for (SourceKind joint : compiler.jointKinds()) {
                if (joint != kind && embedded(manifest, joint) && manifest.classOutput(joint).equals(manifest.classOutput(kind))) {
                    owners.putIfAbsent(joint, kind);
                }
            }
        });
        return owners;
    }

    /**
     * The lock of the application's class outputs, which every development process of the project takes, development
     * mode and test mode alike: a file beside the first of the outputs its compilers write, by name, so that each
     * process finds the same one from its own manifest, whose application part is the same. In test mode with no
     * application output compiled here, that of the tests' outputs; none when the build tool compiles every language.
     *
     * @param manifest The manifest, the application's and not its tests' view
     * @return The lock
     */
    static OutputLock outputLock(DevManifest manifest) {
        TreeSet<Path> outputs = new TreeSet<>();
        for (SourceKind kind : SourceKind.values()) {
            if (!manifest.sourceRoots(kind).isEmpty() && manifest.compileMode(kind) != CompileMode.BUILD_TOOL) {
                outputs.add(manifest.classOutput(kind).toAbsolutePath().normalize());
            }
        }
        if (outputs.isEmpty()) {
            // the build tool compiles the application: two test mode processes may still share the tests' outputs
            return manifest.mode() == DevMode.TEST ? outputLock(manifest.testView()) : OutputLock.none();
        }
        Path first = outputs.first();
        return OutputLock.at(first.resolveSibling(first.getFileName() + ".micronaut-dev.lock"));
    }

    /**
     * Keeps what a process that closes for its generation budget compiled of the siblings for the process relaunched after
     * it, which starts from those classes: no build compiled them.
     *
     * @param manifest The manifest
     */
    static void markRelaunch(DevManifest manifest) {
        SiblingOutput siblings = manifest.siblingOutput();
        if (siblings != null) {
            siblings.markRelaunch();
        }
    }

    static boolean embedded(DevManifest manifest, SourceKind kind) {
        return !manifest.sourceRoots(kind).isEmpty() && manifest.compileMode(kind) != CompileMode.BUILD_TOOL;
    }

    /**
     * Whether the trigger says when a language's output is whole, so that its sources are not watched: an edit the build
     * tool has not compiled yet reloads nothing, and reading the output then would find what its last compilation left,
     * a failed one without its classes. Without a trigger the source watch stays, for an output absent at the start.
     *
     * @param manifest The manifest
     * @param kind The language
     * @return Whether its changes come from the trigger alone
     */
    static boolean toldByTrigger(DevManifest manifest, SourceKind kind) {
        return manifest.buildToolTrigger() != null && manifest.compileMode(kind) == CompileMode.BUILD_TOOL;
    }

    // Brings an output that is there up to date with its sources: the request names no source, and the compiler
    // tells what changed since it last compiled into the output
    private static void compileAtStart(DevManifest manifest, SourceKind kind, SourceCompiler compiler, Map<SourceKind, SourceKind> jointOwners) {
        CompilationRequest request = new CompilationRequest(kind, compilationRoots(manifest, kind, jointOwners), Set.of(), Set.of(), false, compileClasspath(manifest, kind),
            manifest.processorPath(), manifest.classOutput(kind), manifest.generatedSources(kind), compileOptions(manifest, kind, jointOwners))
            .withIncrementalMode(manifest.incrementalMode(kind)).withSiblingOutput(manifest.siblingOutput());
        CompilationResult result = compiler.compile(request);
        if (!result.isSuccess()) {
            throw new IllegalStateException(new CompileFailure(kind, result.diagnostics(), Instant.now()).describe());
        }
        warnings(kind, result).forEach(LOG::warn);
        if (!result.compiledSources().isEmpty()) {
            LOG.info("Compiled {} {} source(s) that changed since the last session in {} ms", result.compiledSources().size(), kind, result.duration().toMillis());
        }
    }

    /**
     * The warnings of a compilation that succeeded, as the console shows them: a build prints them, and those of a
     * compilation that failed are part of its failure.
     *
     * @param kind The language
     * @param result The compilation
     * @return A line for each warning, and for many of them the first and how many there are beside
     */
    static List<String> warnings(SourceKind kind, CompilationResult result) {
        List<CompileDiagnostic> warnings = result.diagnostics().stream().filter(diagnostic -> diagnostic.severity() == CompileDiagnostic.Severity.WARNING).toList();
        List<String> lines = new ArrayList<>();
        for (CompileDiagnostic warning : warnings.subList(0, Math.min(warnings.size(), MAX_WARNINGS))) {
            lines.add((warning.file() == null ? "" : warning.file() + (warning.line() > 0 ? ":" + warning.line() : "") + ": ") + warning.message().strip());
        }
        if (warnings.size() > MAX_WARNINGS) {
            lines.add("and " + (warnings.size() - MAX_WARNINGS) + " more warning(s) of the " + kind.name().toLowerCase(java.util.Locale.ROOT) + " compilation");
        }
        return lines;
    }

    /**
     * Compiles in full every language whose class output does not exist yet: see
     * {@link DevRuntime#compileMissingOutputs(DevManifest, Map)}.
     *
     * @param manifest The manifest
     * @param compilers The compilers by language
     * @throws IllegalStateException if a compilation fails
     */
    static void compileMissingOutputs(DevManifest manifest, Map<SourceKind, SourceCompiler> compilers) {
        for (SourceKind kind : SourceKind.values()) {
            if (kind != SourceKind.PYTHON && manifest.incrementalMode(kind) == IncrementalMode.OPTIMISTIC) {
                LOG.warn("The optimistic incremental mode set for {} sources has no effect: only the Python compiler distinguishes the modes", kind);
            }
        }
        Map<SourceKind, SourceKind> jointOwners = jointOwners(manifest, compilers);
        // decided before anything is compiled: two languages sharing one output are both missing, or neither
        Set<SourceKind> missing = new LinkedHashSet<>();
        for (SourceKind kind : compilers.keySet()) {
            if (!jointOwners.containsKey(kind) && embedded(manifest, kind) && !Files.isDirectory(manifest.classOutput(kind))) {
                missing.add(kind);
            }
        }
        for (Map.Entry<SourceKind, SourceCompiler> entry : compilers.entrySet()) {
            SourceKind kind = entry.getKey();
            if (!missing.contains(kind)) {
                if (!jointOwners.containsKey(kind) && embedded(manifest, kind) && manifest.isCompiledAtStart(kind)) {
                    compileAtStart(manifest, kind, entry.getValue(), jointOwners);
                }
                continue;
            }
            CompilationRequest request = new CompilationRequest(kind, compilationRoots(manifest, kind, jointOwners), Set.of(), Set.of(), true, compileClasspath(manifest, kind),
                manifest.processorPath(), manifest.classOutput(kind), manifest.generatedSources(kind), compileOptions(manifest, kind, jointOwners)).asFull().withIncrementalMode(manifest.incrementalMode(kind)).withSiblingOutput(manifest.siblingOutput());
            CompilationResult result = entry.getValue().compile(request);
            if (!result.isSuccess()) {
                CompileFailure failure = new CompileFailure(kind, result.diagnostics(), Instant.now());
                throw new IllegalStateException(failure.describe());
            }
            warnings(kind, result).forEach(LOG::warn);
            LOG.info("Compiled {} {} source(s) in {} ms", result.compiledSources().size(), kind, result.duration().toMillis());
        }
    }

    /**
     * Compiles a batch's changes for the languages of a manifest, the application's or its tests' view, and
     * what depends on them: the changed sources of each language, then, until nothing new is produced, the
     * sources of every language that reference a class another one changed.
     *
     * @param compilers The compilers, by language
     * @param target The manifest whose roots, outputs and classpaths are compiled
     * @param joint The languages compiled jointly, by owner
     * @param changes The changed sources, by language
     * @param full Whether everything is compiled
     * @param seed The classes changed by an earlier compilation, whose dependents among these sources are compiled too
     * @return What was compiled, or the failure
     */
    static CompileRound round(Map<SourceKind, SourceCompiler> compilers, DevManifest target, Map<SourceKind, SourceKind> joint, Map<SourceKind, SourceChanges> changes, boolean full, Set<String> seed) {
        Map<SourceKind, SourceChanges> sources = new EnumMap<>(SourceKind.class);
        changes.forEach((kind, change) -> sources.merge(joint.getOrDefault(kind, kind), change.settled(), SourceChanges::merge));
        // what another compilation changed reaches every language, as the changes of this batch do
        Set<SourceKind> kinds = full || !seed.isEmpty() ? compilers.keySet() : sources.keySet();
        boolean compiled = false;
        Set<SourceKind> compiledKinds = new LinkedHashSet<>();
        Set<String> affectedClasses = new LinkedHashSet<>();
        // what each language already took into account: its own outputs, whose dependents among its sources it
        // selected itself, and what it was told about
        Map<SourceKind, Set<String>> known = new EnumMap<>(SourceKind.class);
        for (SourceKind kind : kinds) {
            SourceCompiler compiler = compilers.get(kind);
            if (compiler == null || joint.containsKey(kind) || !embedded(target, kind)) {
                continue;
            }
            SourceChanges change = sources.getOrDefault(kind, SourceChanges.NONE);
            CompilationRequest request = new CompilationRequest(kind, compilationRoots(target, kind, joint), change.changed(), change.deleted(),
                full || !target.isIncremental(), compileClasspath(target, kind), target.processorPath(),
                target.classOutput(kind), target.generatedSources(kind), compileOptions(target, kind, joint)).withIncrementalMode(target.incrementalMode(kind)).withSiblingOutput(target.siblingOutput());
            if (!seed.isEmpty()) {
                request = request.withAffectedClasses(seed);
            }
            CompilationResult result = compile(compiler, request);
            if (!result.isSuccess()) {
                return CompileRound.failed(new CompileFailure(kind, result.diagnostics(), Instant.now()));
            }
            compiled = true;
            compiledKinds.add(kind);
            affectedClasses.addAll(result.compiledClasses());
            known.computeIfAbsent(kind, k -> new LinkedHashSet<>()).addAll(result.compiledClasses());
            warnings(kind, result).forEach(LOG::warn);
            LOG.info("Compiled {} {} source(s) in {} ms", result.compiledSources().size(), kind, result.duration().toMillis());
        }
        // a change in one language reaches the others: their sources that reference a changed class are
        // recompiled too, and fail rather than keep bytecode linked against what is gone
        // until nothing new is produced: a Groovy class recompiled for a Java change may itself be what a
        // Java source depends on, and Java was visited first
        boolean produced = compiledLanguages(compilers, target, joint) > 1;
        for (int pass = 0; pass < MAX_PROPAGATION_PASSES && produced; pass++) {
            produced = false;
            for (Map.Entry<SourceKind, SourceCompiler> entry : compilers.entrySet()) {
                SourceKind kind = entry.getKey();
                // a language compiled in this batch for its own changes is visited again: an unchanged source of
                // it that references what another language changed was not selected the first time. It is told
                // only what it does not know yet, so it does not recompile the dependents of its own classes
                if (joint.containsKey(kind) || !embedded(target, kind)) {
                    continue;
                }
                Set<String> knownToKind = known.computeIfAbsent(kind, k -> new LinkedHashSet<>());
                Set<String> fresh = new LinkedHashSet<>(affectedClasses);
                fresh.removeAll(knownToKind);
                if (fresh.isEmpty()) {
                    continue;
                }
                knownToKind.addAll(fresh);
                CompilationRequest request = new CompilationRequest(kind, compilationRoots(target, kind, joint), Set.of(), Set.of(), false, compileClasspath(target, kind),
                    target.processorPath(), target.classOutput(kind), target.generatedSources(kind), compileOptions(target, kind, joint)).withAffectedClasses(fresh).withIncrementalMode(target.incrementalMode(kind)).withSiblingOutput(target.siblingOutput());
                CompilationResult result = compile(entry.getValue(), request);
                if (!result.isSuccess()) {
                    return CompileRound.failed(new CompileFailure(kind, result.diagnostics(), Instant.now()));
                }
                warnings(kind, result).forEach(LOG::warn);
                if (result.status() == CompilationResult.Status.SUCCESS) {
                    compiledKinds.add(kind);
                    affectedClasses.addAll(result.compiledClasses());
                    knownToKind.addAll(result.compiledClasses());
                    produced |= !result.compiledClasses().isEmpty();
                    LOG.info("Compiled {} {} source(s) that depend on the changed classes in {} ms", result.compiledSources().size(), kind, result.duration().toMillis());
                }
            }
        }
        return new CompileRound(null, compiled, compiledKinds, affectedClasses);
    }

    /**
     * Runs a compilation of a round: a compiler or a processor that throws, rather than reports an error, fails it as an
     * error does, so that the failure page shows what it threw and the batch comes again with the next one.
     */
    private static CompilationResult compile(SourceCompiler compiler, CompilationRequest request) {
        long start = System.nanoTime();
        try {
            return compiler.compile(request);
        } catch (RuntimeException | LinkageError | AssertionError e) {
            LOG.debug("The {} compilation threw", request.kind(), e);
            CompileDiagnostic thrown = new CompileDiagnostic(CompileDiagnostic.Severity.ERROR, "The compiler or a processor threw " + trace(e), null, 0, 0);
            return new CompilationResult(CompilationResult.Status.FAILED, List.of(thrown), request.changed(), Set.of(), Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /**
     * @param thrown What a compilation or a reload threw
     * @return It and its causes, each with the top of its stack
     */
    static String trace(Throwable thrown) {
        StringBuilder text = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable cause = thrown; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause != thrown) {
                text.append("\nCaused by: ");
            }
            text.append(cause);
            StackTraceElement[] frames = cause.getStackTrace();
            int shown = Math.min(frames.length, TRACE_FRAMES);
            for (int i = 0; i < shown; i++) {
                text.append("\n\tat ").append(frames[i]);
            }
            if (frames.length > shown) {
                text.append("\n\t... ").append(frames.length - shown).append(" more");
            }
        }
        return text.toString();
    }

    /**
     * @param compilers The compilers, by language
     * @param target The manifest whose languages are compiled
     * @param jointOwners The languages compiled jointly with another, by that other one
     * @return How many languages the launcher compiles itself: those with a compiler, sources and the embedded mode,
     * not compiled jointly with another
     */
    private static int compiledLanguages(Map<SourceKind, SourceCompiler> compilers, DevManifest target, Map<SourceKind, SourceKind> jointOwners) {
        int languages = 0;
        for (SourceKind kind : compilers.keySet()) {
            if (!jointOwners.containsKey(kind) && embedded(target, kind)) {
                languages++;
            }
        }
        return languages;
    }
}
