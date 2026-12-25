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
import io.micronaut.typescript.compiler.TypeScriptCompilationException;
import io.micronaut.typescript.compiler.TypeScriptCompiler;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModelFile;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.processing.TypeScriptIncrement;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * A compilation that keeps its output and compiles the sources that changed.
 *
 * <p>The sources that changed are compiled against the declarations and the model the last compilation kept of the
 * others, as the tests of an application are compiled against the application. What they declare is then compared
 * with what they declared: their declarations, as the TypeScript compiler writes them, and their model without the
 * lines it names. Where both are what they were, no other source can tell the difference, and no Java type or bean
 * definition changes: their modules alone are written again. Where they differ, the sources that import them and
 * those whose model names one of their types are compiled with them, and compared in turn, until nothing more
 * differs. So are the sources that declare what one of their types extends, or extended: the Java type of a class
 * names every class that extends it. A source whose declarations are written with those of one that differs, because
 * it exports the other again or declares something of a type of the other, counts as one that differs for the sources
 * that import it, although its own declarations read the same.</p>
 *
 * <p>What the Java compiler and the processors write goes to a directory of its own first. Each file there belongs to
 * a source, by the name of a Java type that was written for the source, or is written from every source. A Java type
 * whose source a visitor writes belongs to the source of the class the visitor says it is written for, whatever its
 * name, and one it writes for the classes of several sources is written again from all of them. A file that is none of
 * these, and is not what the output has, is one this compilation cannot tell whole from partial: it then compiles
 * every source instead. Where the output has a file of which nothing says what it was written for, every source is
 * compiled whenever one of them declares something else.</p>
 */
@Internal
final class TypeScriptIncrementalCompile {

    private static final String FUNCTIONS = "functions";
    private static final String DECLARATION_ENDING = ".d.ts";
    private static final String STAGE = "incremental-stage";
    private static final String MODULES = "META-INF/micronaut/typescript/modules/";
    private static final String CLASS_SUFFIX = ".class";
    private static final String TYPE_HIERARCHY = "$TypeHierarchy$$";
    // who a file that is written from every source belongs to: the processor's lists, and what this compilation keeps
    private static final String AGGREGATE = "#";
    private static final String KEPT = "#kept";
    private static final String LIBRARY = "#library";
    private static final String VISITED = "#visited";
    private static final List<String> AGGREGATES = List.of("imports", "tests", "native", FUNCTIONS);
    // a specifier a source imports from: after from, import, import( and require(, and a referenced path
    private static final Pattern SPECIFIER = Pattern.compile("(?:\\bfrom\\s*|\\bimport\\s*\\(?\\s*|\\brequire\\s*\\(\\s*|\\bpath\\s*=\\s*)([\"'])([^\"'\\n]+)\\1");
    // declarations that say what they export or import are a module, whose names only those that import it see
    private static final Pattern MODULE = Pattern.compile("(?m)^\\s*(?:export|import)\\b");
    private static final Pattern AMBIENT = Pattern.compile("\\bdeclare\\s+(?:global|module)\\b");

    private final TypeScriptCompile compile;
    private final Map<String, String> sources;
    private final TypeScriptCompile.Library before;
    private final Path project;
    private final Map<String, JavaApiTypings.FunctionType> functionTypes;
    // started when the first source is compiled: a run that finds nothing changed starts no process
    private final Supplier<TypeScriptCompiler> compiler;
    private final Consumer<String> messages;
    private final Path output;
    private final Path work;

    /**
     * @param compile The compilation
     * @param sources The sources by their path below the source directory, in the order they are compiled in
     * @param before What the class path keeps of the sources compiled before, without what the sources replace
     * @param project The project directory of the TypeScript compiler
     * @param functionTypes The functional interfaces the declarations of the Java API offer a function for
     * @param compiler Gives the TypeScript compiler, and starts it where it is not running
     * @param messages Receives the errors and warnings
     */
    TypeScriptIncrementalCompile(TypeScriptCompile compile, Map<String, String> sources, TypeScriptCompile.Library before, Path project,
                                 Map<String, JavaApiTypings.FunctionType> functionTypes, Supplier<TypeScriptCompiler> compiler, Consumer<String> messages) {
        this.compile = compile;
        this.sources = sources;
        this.before = before;
        this.project = project;
        this.functionTypes = functionTypes;
        this.compiler = compiler;
        this.messages = messages;
        this.output = compile.output();
        this.work = compile.work();
    }

    /**
     * Removes the output and the record of a compilation that has no sources any more.
     *
     * @param output The output directory
     * @param work The work directory
     * @throws IOException If they cannot be removed
     */
    static void forget(Path output, Path work) throws IOException {
        if (TypeScriptIncrementalRecord.read(work) != null) {
            TypeScriptIncrementalRecord.remove(work);
            deleteRecursively(output);
        }
    }

    /**
     * @return Whether the sources compiled
     * @throws IOException If the output cannot be read or written
     */
    boolean run() throws IOException {
        String configuration = digest(TscApiClient.COMPILER_VERSION + "\n" + TypeScriptCompiler.emittedForm() + "\n" + compile.configuration() + "\n" + library());
        Map<String, String> hashes = new LinkedHashMap<>();
        sources.forEach((path, text) -> hashes.put(path, digest(text)));
        Kept last = kept();
        if (last != null && last.record().configuration().equals(configuration) && Files.isDirectory(output)) {
            TypeScriptIncrementalRecord record = last.record();
            Set<String> changed = new LinkedHashSet<>();
            hashes.forEach((path, hash) -> {
                TypeScriptIncrementalRecord.Source kept = record.sources().get(path);
                if (kept == null || !kept.hash.equals(hash)) {
                    changed.add(path);
                }
            });
            Set<String> deleted = new LinkedHashSet<>(record.sources().keySet());
            deleted.removeAll(sources.keySet());
            if (changed.isEmpty() && deleted.isEmpty()) {
                compile.compiled(List.of(), new TypeScriptCompile.Changes(Set.of(), Set.of()));
                return true;
            }
            Boolean compiled = some(last, changed, deleted, hashes);
            if (compiled != null) {
                return compiled;
            }
        }
        return all(configuration, hashes);
    }

    // What the class path keeps of the sources compiled before, as the sources of this compilation see it: the
    // declarations, and the models without the lines they name. A directory of classes can keep other declarations
    // beside the same classes: an interface that has properties alone has no class, and neither has an alias.
    private String library() {
        StringBuilder kept = new StringBuilder();
        new TreeMap<>(before.declarations()).forEach((path, text) -> kept.append(path).append('\n').append(text).append('\n'));
        new TreeMap<>(before.model()).forEach((path, module) -> kept.append(TypeScriptModelFile.write(Map.of(path, new TypeScriptModel.Module(module.fileName(), module.packageName(),
            module.types(), module.reassignedVariables(), module.javaImports(), Map.of(), module.superArguments(), module.documentation())))).append('\n'));
        return kept.append(new TreeMap<>(before.names())).toString();
    }

    // Compiles every source into a directory of its own, which becomes the output where they compile
    private boolean all(String configuration, Map<String, String> hashes) throws IOException {
        Path stage = work.resolve(STAGE);
        deleteRecursively(stage);
        TypeScriptCompiler.Result compiled;
        try {
            compiled = compiler.get().compile(sources, before.declarations(), before.model());
        } catch (TypeScriptCompilationException e) {
            report(e);
            return false;
        }
        Map<String, TypeScriptModel.Module> fresh = byPath(compiled.modules());
        Map<String, TypeScriptModel.Module> own = new LinkedHashMap<>();
        for (String path : sources.keySet()) {
            TypeScriptModel.Module module = fresh.get(path);
            if (module != null) {
                own.put(path, module);
            }
        }
        TypeScriptIncrement.Outcome outcome = compile.process(compiled, functionTypes, messages, stage, compile.classpath(),
            new TypeScriptIncrement(own, Map.of(), false, false, Map.of()));
        if (outcome == null) {
            return false;
        }
        keep(stage, own, compiled.declarations(), own.keySet());
        TypeScriptIncrementalRecord.remove(work);
        deleteRecursively(output);
        Files.createDirectories(output.toAbsolutePath().getParent());
        moveTree(stage, output);
        TypeScriptIncrementalRecord record = new TypeScriptIncrementalRecord(configuration);
        Owners owners = new Owners();
        outcome.owners().forEach(owners::add);
        outcome.library().keySet().forEach(name -> owners.add(name, LIBRARY));
        record.libraryStubs().putAll(outcome.library());
        String functions = outcome.aggregates().get(FUNCTIONS);
        if (functions != null) {
            owners.add(functions, AGGREGATE + FUNCTIONS);
        }
        outcome.visitedTypes().forEach(name -> owners.add(name, VISITED));
        own.forEach((path, module) -> record.sources().put(path, new TypeScriptIncrementalRecord.Source(hashes.getOrDefault(path, ""), signature(path, compiled.declarations(), module),
            new TreeSet<>(), outcome.facts().getOrDefault(path, TypeScriptIncrement.Facts.NONE))));
        for (String file : relativeFiles(output)) {
            String owner = owner(file, owners, outcome.aggregates());
            if (isVisited(file, owner, outcome)) {
                record.visited().add(file);
            } else if (owner == null || owner.equals(VISITED)) {
                record.unowned().add(file);
            } else if (owner.equals(LIBRARY)) {
                record.libraryOutputs().add(file);
            } else if (owner.startsWith(AGGREGATE)) {
                if (!owner.equals(KEPT)) {
                    record.aggregates().computeIfAbsent(owner.substring(1), ignored -> new TreeSet<>()).add(file);
                }
            } else {
                TypeScriptIncrementalRecord.Source source = record.sources().get(owner);
                if (source != null) {
                    source.outputs.add(file);
                }
            }
        }
        record.write(work, own);
        Map<String, String> declared = new HashMap<>();
        Map<String, String> keys = new HashMap<>();
        own.keySet().forEach(path -> declared(path, compiled.declarations(), declared, keys));
        remember(record, own, declared, keys);
        compile.compiled(own.keySet(), null);
        return true;
    }

    // Compiles the sources that changed and those that depend on what changed of them. Null where that cannot be
    // told from a compilation of all the sources, which then follows.
    private @Nullable Boolean some(Kept last, Set<String> changed, Set<String> deleted, Map<String, String> hashes) throws IOException {
        TypeScriptIncrementalRecord record = last.record();
        Map<String, TypeScriptModel.Module> keptModels = last.models();
        if (!keptModels.keySet().containsAll(record.sources().keySet())) {
            return null;
        }
        // what the others import of a source: its declarations, and the path they are imported by
        Map<String, String> keptDeclarations = last.declarations();
        Map<String, String> declarationKeys = last.keys();
        Set<String> known = new LinkedHashSet<>(sources.keySet());
        known.addAll(record.sources().keySet());
        Map<String, Set<String>> imports = new HashMap<>();
        sources.forEach((path, text) -> imports.put(path, imports(path, text, known)));
        Set<String> batch = new LinkedHashSet<>(changed);
        TypeScriptCompiler.Result compiled;
        Map<String, TypeScriptModel.Module> fresh;
        Map<String, String> signatures = new HashMap<>();
        Set<String> structural = new LinkedHashSet<>();
        while (true) {
            // nothing is kept of a test file for others to import: one that is imported is compiled with its importer
            boolean added = true;
            while (added) {
                added = false;
                for (String path : List.copyOf(batch)) {
                    for (String imported : imports.getOrDefault(path, Set.of())) {
                        if (sources.containsKey(imported) && !keptDeclarations.containsKey(imported) && batch.add(imported)) {
                            added = true;
                        }
                    }
                }
            }
            Map<String, String> compiling = new LinkedHashMap<>();
            for (Map.Entry<String, String> source : sources.entrySet()) {
                if (batch.contains(source.getKey())) {
                    compiling.put(source.getKey(), source.getValue());
                }
            }
            Map<String, String> library = new LinkedHashMap<>(before.declarations());
            Map<String, TypeScriptModel.Module> models = new LinkedHashMap<>(before.model());
            for (String path : sources.keySet()) {
                String key = declarationKeys.get(path);
                TypeScriptModel.Module module = keptModels.get(path);
                if (key != null && module != null && !batch.contains(path)) {
                    library.put(key, keptDeclarations.get(path));
                    models.put(key, module);
                }
            }
            if (compiling.isEmpty()) {
                compiled = new TypeScriptCompiler.Result(List.of(), List.copyOf(models.values()), Map.of(), Map.of(), Map.of());
            } else {
                try {
                    compiled = compiler.get().compile(compiling, library, models);
                } catch (TypeScriptCompilationException e) {
                    report(e);
                    return false;
                }
            }
            fresh = byPath(compiled.modules());
            structural.clear();
            for (String path : batch) {
                TypeScriptModel.Module module = fresh.get(path);
                if (module == null) {
                    return null;
                }
                String signature = signature(path, compiled.declarations(), module);
                signatures.put(path, signature);
                TypeScriptIncrementalRecord.Source kept = record.sources().get(path);
                if (kept == null || !kept.signature.equals(signature)) {
                    structural.add(path);
                }
            }
            Set<String> different = new LinkedHashSet<>(structural);
            different.addAll(deleted);
            if (different.isEmpty()) {
                break;
            }
            // the types of the sources that declare something else: those that changed, came or went
            Set<String> types = new LinkedHashSet<>();
            for (String path : different) {
                String declarations = compiled.declarations().get(path);
                if (declarations == null) {
                    // a source that declares nothing of its own, or one that went
                    declarations = sources.get(path);
                }
                String declared = keptDeclarations.get(path);
                if (declarations != null && isGlobal(declarations) || declared != null && isGlobal(declared)) {
                    // what it declares, or declared, every source sees
                    return null;
                }
                Map<String, String> were = types(path, keptModels.get(path));
                Map<String, String> are = types(path, fresh.get(path));
                were.forEach((name, written) -> {
                    if (!written.equals(are.get(name))) {
                        types.add(name);
                    }
                });
                are.keySet().stream().filter(name -> !were.containsKey(name)).forEach(types::add);
            }
            // a source whose declarations are written with those of another declares what the other declares: one
            // that exports the other again, or returns a type of it, reads the same as it did and means something else
            Set<String> affected = new LinkedHashSet<>(different);
            boolean reached = true;
            while (reached) {
                reached = false;
                for (String path : sources.keySet()) {
                    if (affected.contains(path)) {
                        continue;
                    }
                    String declarations = batch.contains(path) ? compiled.declarations().getOrDefault(path, sources.get(path)) : keptDeclarations.get(path);
                    if (declarations != null && imports(path, declarations, known).stream().anyMatch(affected::contains)) {
                        affected.add(path);
                        reached = true;
                    }
                }
            }
            Set<String> extended = new LinkedHashSet<>(declaringExtended(types, keptModels));
            extended.addAll(declaringExtended(types, own(batch, fresh, keptModels)));
            Set<String> more = new LinkedHashSet<>();
            for (String path : sources.keySet()) {
                if (batch.contains(path)) {
                    continue;
                }
                TypeScriptModel.Module module = keptModels.get(path);
                if (module == null || extended.contains(path) || imports.getOrDefault(path, Set.of()).stream().anyMatch(affected::contains) || names(path, module, types)) {
                    more.add(path);
                }
            }
            if (more.isEmpty()) {
                break;
            }
            batch.addAll(more);
        }
        boolean modulesOnly = structural.isEmpty() && deleted.isEmpty();
        if (!modulesOnly && !record.unowned().isEmpty()) {
            // what changed may be what one of those files was written from
            return null;
        }
        Map<String, TypeScriptModel.Module> own = own(batch, fresh, keptModels);
        if (!own.keySet().containsAll(sources.keySet())) {
            return null;
        }
        Map<String, TypeScriptIncrement.Facts> keptFacts = new HashMap<>();
        for (String path : sources.keySet()) {
            TypeScriptIncrementalRecord.Source kept = record.sources().get(path);
            if (kept != null && (!batch.contains(path) || modulesOnly)) {
                keptFacts.put(path, kept.facts);
            }
        }
        Path stage = work.resolve(STAGE);
        deleteRecursively(stage);
        List<Path> against = new ArrayList<>(compile.classpath());
        against.add(output);
        TypeScriptIncrement.Outcome outcome = compile.process(compiled, functionTypes, messages, stage, against, new TypeScriptIncrement(own, keptFacts, modulesOnly, !record.visited().isEmpty(), Map.copyOf(record.libraryStubs())));
        if (outcome == null) {
            return false;
        }
        keep(stage, own, compiled.declarations(), batch);
        Map<String, String> declared = new HashMap<>(keptDeclarations);
        Map<String, String> keys = new HashMap<>(declarationKeys);
        for (String path : deleted) {
            declared.remove(path);
            keys.remove(path);
        }
        for (String path : batch) {
            declared(path, compiled.declarations(), declared, keys);
        }
        Boolean applied = apply(record, stage, outcome, own, batch, deleted, modulesOnly, hashes, signatures);
        if (applied != null && applied) {
            remember(record, own, declared, keys);
        }
        return applied;
    }

    // Makes the output what a compilation of every source would have written, from what was written for some
    private @Nullable Boolean apply(TypeScriptIncrementalRecord record, Path stage, TypeScriptIncrement.Outcome outcome, Map<String, TypeScriptModel.Module> own,
                                    Set<String> batch, Set<String> deleted, boolean modulesOnly, Map<String, String> hashes, Map<String, String> signatures) throws IOException {
        Owners owners = new Owners();
        record.sources().forEach((path, source) -> source.facts.stubs().forEach(name -> owners.add(name, path)));
        record.libraryStubs().keySet().forEach(name -> owners.add(name, LIBRARY));
        outcome.owners().forEach(owners::add);
        outcome.library().keySet().forEach(name -> owners.add(name, LIBRARY));
        String functions = outcome.aggregates().get(FUNCTIONS);
        if (functions != null) {
            owners.add(functions, AGGREGATE + FUNCTIONS);
        }
        outcome.visitedTypes().forEach(name -> owners.add(name, VISITED));
        // the files of the sources that are not compiled now
        Map<String, String> others = new HashMap<>();
        record.sources().forEach((path, source) -> {
            if (!batch.contains(path) && !deleted.contains(path)) {
                source.outputs.forEach(file -> others.put(file, path));
            }
        });
        Map<String, Set<String>> written = new LinkedHashMap<>();
        Set<String> visited = new TreeSet<>();
        Set<String> moved = new TreeSet<>();
        for (String file : relativeFiles(stage)) {
            String owner = owner(file, owners, outcome.aggregates());
            if (owner != null && !owner.equals(others.getOrDefault(file, owner))) {
                // written for two sources, of which this compilation knows one
                return null;
            }
            if (isVisited(file, owner, outcome)) {
                visited.add(file);
                moved.add(file);
            } else if (owner != null && !owner.equals(VISITED)) {
                written.computeIfAbsent(owner, ignored -> new TreeSet<>()).add(file);
                moved.add(file);
            } else if (!Files.isRegularFile(output.resolve(file)) || Files.mismatch(stage.resolve(file), output.resolve(file)) != -1L) {
                // written from some of the sources, by something that may write it from all of them
                return null;
            }
        }
        TypeScriptIncrementalRecord.remove(work);
        Set<String> removed = new TreeSet<>();
        for (String path : deleted) {
            TypeScriptIncrementalRecord.Source source = record.sources().remove(path);
            if (source != null) {
                removed.addAll(source.outputs);
            }
        }
        for (String path : batch) {
            TypeScriptIncrementalRecord.Source source = record.sources().computeIfAbsent(path,
                ignored -> new TypeScriptIncrementalRecord.Source("", "", new TreeSet<>(), TypeScriptIncrement.Facts.NONE));
            if (!modulesOnly) {
                removed.addAll(source.outputs);
                source.outputs.clear();
            }
            source.hash = hashes.getOrDefault(path, "");
            source.signature = signatures.getOrDefault(path, "");
            source.facts = outcome.facts().getOrDefault(path, source.facts);
        }
        // a Java type written for a type of the sources compiled before, which no signature of these names any more
        Owners gone = new Owners();
        record.libraryStubs().keySet().stream().filter(name -> !outcome.library().containsKey(name)).forEach(name -> gone.add(name, LIBRARY));
        for (String file : List.copyOf(record.libraryOutputs())) {
            if (LIBRARY.equals(owner(file, gone, Map.of()))) {
                removed.add(file);
                record.libraryOutputs().remove(file);
            }
        }
        record.libraryStubs().clear();
        record.libraryStubs().putAll(outcome.library());
        record.libraryOutputs().addAll(written.getOrDefault(LIBRARY, Set.of()));
        written.forEach((owner, files) -> {
            TypeScriptIncrementalRecord.Source source = record.sources().get(owner);
            if (source != null) {
                source.outputs.addAll(files);
            }
        });
        for (String kind : AGGREGATES) {
            Set<String> files = written.getOrDefault(AGGREGATE + kind, Set.of());
            if (!files.isEmpty() || !modulesOnly) {
                // written again, or no longer written: a compilation of the modules alone leaves what it does not write
                removed.addAll(record.aggregates().getOrDefault(kind, Set.of()));
                record.aggregates().remove(kind);
                if (!files.isEmpty()) {
                    record.aggregates().put(kind, new TreeSet<>(files));
                }
            }
        }
        if (outcome.visitedAll() && !modulesOnly) {
            removed.addAll(record.visited());
            record.visited().clear();
            record.visited().addAll(visited);
        }
        removed.removeAll(moved);
        for (String file : removed) {
            Path target = output.resolve(file);
            Files.deleteIfExists(target);
            // a directory that is left empty is no part of what a compilation of every source writes
            for (Path directory = target.getParent(); directory != null && !directory.equals(output); directory = directory.getParent()) {
                try (Stream<Path> left = Files.list(directory)) {
                    if (left.findAny().isPresent()) {
                        break;
                    }
                } catch (IOException e) {
                    break;
                }
                Files.delete(directory);
            }
        }
        for (String file : moved) {
            Path target = output.resolve(file);
            Files.createDirectories(target.getParent());
            Files.move(stage.resolve(file), target, StandardCopyOption.REPLACE_EXISTING);
        }
        deleteRecursively(stage);
        record.write(work, own);
        compile.compiled(batch, new TypeScriptCompile.Changes(moved, removed));
        return true;
    }

    // Writes beside the classes what a later compilation needs of the sources, as a compilation of all of them
    // does: the declarations of those that were compiled, and the model and the names of all
    private void keep(Path stage, Map<String, TypeScriptModel.Module> own, Map<String, String> declarations, Set<String> compiled) throws IOException {
        Map<String, TypeScriptModel.Module> model = new LinkedHashMap<>();
        List<String> imported = new ArrayList<>();
        for (Map.Entry<String, TypeScriptModel.Module> source : own.entrySet()) {
            String path = source.getKey();
            if (TypeScriptCompile.isVitestFile(path)) {
                continue;
            }
            model.put(path, source.getValue());
            if (!path.endsWith(DECLARATION_ENDING)) {
                imported.add(path);
            }
            if (compiled.contains(path)) {
                Map<String, String> declared = new HashMap<>();
                Map<String, String> keys = new HashMap<>();
                declared(path, declarations, declared, keys);
                Path kept = stage.resolve(TypeScriptCompile.DECLARATIONS + keys.get(path));
                Files.createDirectories(kept.getParent());
                Files.writeString(kept, declared.getOrDefault(path, ""));
            }
        }
        Path file = stage.resolve(TypeScriptCompile.MODEL);
        Files.createDirectories(file.getParent());
        Files.writeString(file, TypeScriptModelFile.write(model));
        String name = compile.name();
        if (name != null) {
            Files.writeString(stage.resolve(TypeScriptCompile.LIBRARY_NAME), name);
            StringBuilder imports = new StringBuilder();
            TypeScriptCompile.names(name, imported).forEach((from, path) -> imports.append(from).append(" /").append(path).append(".js\n"));
            Files.writeString(stage.resolve(NpmPackages.IMPORTS_FILE), imports);
        }
    }

    // What is kept of a source for those that import it: the declarations the compiler wrote for it, by the path they
    // are imported by, or the source itself where it holds nothing but declarations. Nothing is kept of a test file.
    private void declared(String path, Map<String, String> declarations, Map<String, String> declared, Map<String, String> keys) {
        if (TypeScriptCompile.isVitestFile(path)) {
            declared.remove(path);
            keys.remove(path);
            return;
        }
        String written = declarations.get(path);
        declared.put(path, written == null ? sources.getOrDefault(path, "") : written);
        keys.put(path, written == null ? path : TypeScriptCompiler.declarationPath(path));
    }

    // What the last compilation left: as the session of the compilation has it, where the record is the file it
    // wrote, and otherwise as the work directory and the output have it. Null where there is no record. The session
    // is the caller's, which closes it.
    @SuppressWarnings("resource")
    private @Nullable Kept kept() throws IOException {
        TypeScriptCompile.Session session = compile.session();
        String stamp = TypeScriptIncrementalRecord.stamp(work);
        if (session != null && session.record(work) instanceof Kept kept && kept.stamp().equals(stamp)) {
            return kept;
        }
        TypeScriptIncrementalRecord record = TypeScriptIncrementalRecord.read(work);
        if (record == null) {
            return null;
        }
        Map<String, String> declared = new HashMap<>();
        Map<String, String> keys = new HashMap<>();
        for (String path : record.sources().keySet()) {
            for (String key : List.of(TypeScriptCompiler.declarationPath(path), path)) {
                Path file = output.resolve(TypeScriptCompile.DECLARATIONS + key);
                if (Files.isRegularFile(file)) {
                    declared.put(path, Files.readString(file));
                    keys.put(path, key);
                    break;
                }
            }
        }
        return new Kept(record, TypeScriptIncrementalRecord.models(work), declared, keys, "");
    }

    // the session is the caller's, which closes it
    @SuppressWarnings("resource")
    private void remember(TypeScriptIncrementalRecord record, Map<String, TypeScriptModel.Module> models, Map<String, String> declared, Map<String, String> keys) {
        TypeScriptCompile.Session session = compile.session();
        String stamp = TypeScriptIncrementalRecord.stamp(work);
        if (session != null && stamp != null) {
            session.record(work, new Kept(record, Map.copyOf(models), Map.copyOf(declared), Map.copyOf(keys), stamp));
        }
    }

    // Whether a file is what the visitors wrote from the classes of every source, and is whole
    private static boolean isVisited(String file, @Nullable String owner, TypeScriptIncrement.Outcome outcome) {
        return outcome.visitedAll() && (owner == null ? outcome.visited().contains(file) : owner.equals(VISITED));
    }

    // The source a file of the output was written for, or what it is where it is written from every source; null
    // for a file that is neither
    private @Nullable String owner(String file, Owners owners, Map<String, String> aggregates) {
        if (file.equals(TypeScriptCompile.MODEL) || file.equals(TypeScriptCompile.LIBRARY_NAME) || file.equals(NpmPackages.IMPORTS_FILE)) {
            return KEPT;
        }
        for (String kind : AGGREGATES) {
            if (file.equals(aggregates.get(kind))) {
                return AGGREGATE + kind;
            }
        }
        if (file.startsWith(MODULES)) {
            String module = file.substring(MODULES.length());
            module = module.endsWith(".js.lines") ? module.substring(0, module.length() - ".js.lines".length())
                : module.endsWith(".js") ? module.substring(0, module.length() - ".js".length()) : module;
            return sources.containsKey(module + ".ts") ? module + ".ts" : null;
        }
        if (file.startsWith(TypeScriptCompile.DECLARATIONS)) {
            String kept = file.substring(TypeScriptCompile.DECLARATIONS.length());
            String source = kept.endsWith(DECLARATION_ENDING) ? kept.substring(0, kept.length() - DECLARATION_ENDING.length()) + ".ts" : kept;
            return sources.containsKey(source) ? source : sources.containsKey(kept) ? kept : null;
        }
        if (file.endsWith(CLASS_SUFFIX) && !file.startsWith("META-INF/")) {
            return owners.of(file.substring(0, file.length() - CLASS_SUFFIX.length()).replace('/', '.'));
        }
        if (file.startsWith("META-INF/")) {
            // an entry that is named by a class, with or without an ending
            String entry = file.substring(file.lastIndexOf('/') + 1);
            String owner = owners.of(entry);
            int ending = entry.lastIndexOf('.');
            return owner != null || ending < 0 ? owner : owners.of(entry.substring(0, ending));
        }
        return null;
    }

    // A digest of what a source declares, to the other sources and to Java: its declarations, or the source itself
    // where it is nothing but declarations, and its model without the lines its declarations are on
    private String signature(String path, Map<String, String> declarations, TypeScriptModel.Module module) {
        TypeScriptModel.Module declared = new TypeScriptModel.Module(path, module.packageName(), module.types(), module.reassignedVariables(), module.javaImports(),
            Map.of(), module.superArguments(), module.documentation());
        return digest(declarations.getOrDefault(path, sources.getOrDefault(path, "")) + "\n" + TypeScriptModelFile.write(Map.of(path, declared)));
    }

    // The model of every source: of those being compiled as it is now, and of the others as it was kept
    private Map<String, TypeScriptModel.Module> own(Set<String> batch, Map<String, TypeScriptModel.Module> fresh, Map<String, TypeScriptModel.Module> kept) {
        Map<String, TypeScriptModel.Module> own = new LinkedHashMap<>();
        for (String path : sources.keySet()) {
            TypeScriptModel.Module module = batch.contains(path) ? fresh.get(path) : kept.get(path);
            if (module != null) {
                own.put(path, module);
            }
        }
        return own;
    }

    // The sources that declare what the types extend, all the way up. The Java type of a class names every class that
    // extends it, since it hands an object of one to Java as that class: where a class comes, goes, or is another,
    // the Java types of all it extends are written again.
    private static Set<String> declaringExtended(Set<String> types, Map<String, TypeScriptModel.Module> models) {
        Map<String, String> declaring = new HashMap<>();
        Map<String, String> superclasses = new HashMap<>();
        models.forEach((path, module) -> module.types().forEach(type -> {
            declaring.put(type.qualifiedName(), path);
            if (type.superclass() != null) {
                superclasses.put(type.qualifiedName(), type.superclass().name());
            }
        }));
        Set<String> found = new LinkedHashSet<>();
        for (String type : types) {
            Set<String> seen = new LinkedHashSet<>();
            for (String extended = superclasses.get(type); extended != null && seen.add(extended); extended = superclasses.get(extended)) {
                String path = declaring.get(extended);
                if (path != null) {
                    found.add(path);
                }
            }
        }
        return found;
    }

    // The types a source declares, each as the model has it, by their qualified name
    private static Map<String, String> types(String path, TypeScriptModel.@Nullable Module module) {
        Map<String, String> types = new LinkedHashMap<>();
        if (module != null) {
            for (TypeScriptModel.Type type : module.types()) {
                types.put(type.qualifiedName(), TypeScriptModelFile.write(Map.of(path, new TypeScriptModel.Module(path, module.packageName(), List.of(type), List.of(), List.of(),
                    Map.of(), Map.of(), Map.of()))));
            }
        }
        return types;
    }

    // Whether what a source declares is seen by sources that do not import it: it is no module, or it declares
    // into the global scope or into another module
    private static boolean isGlobal(String declarations) {
        return !MODULE.matcher(declarations).find() || AMBIENT.matcher(declarations).find();
    }

    // Whether the model of a source names one of the types
    private static boolean names(String path, TypeScriptModel.Module module, Set<String> types) {
        if (types.isEmpty()) {
            return false;
        }
        String written = TypeScriptModelFile.write(Map.of(path, module));
        for (String type : types) {
            if (written.contains("\"" + type + "\"")) {
                return true;
            }
        }
        return false;
    }

    // The sources a source imports from, of those that are known: a specifier that starts with a dot is a path
    // from the directory of the source, and one that starts with the name of the package is a path from the top
    private Set<String> imports(String path, String text, Set<String> known) {
        Set<String> imported = new LinkedHashSet<>();
        String name = compile.name();
        Matcher specifiers = SPECIFIER.matcher(text);
        while (specifiers.find()) {
            String specifier = specifiers.group(2);
            String from;
            if (specifier.startsWith(".")) {
                int directory = path.lastIndexOf('/');
                from = normalize((directory < 0 ? "" : path.substring(0, directory + 1)) + specifier);
            } else if (name != null && (specifier.equals(name) || specifier.startsWith(name + "/"))) {
                from = specifier.equals(name) ? "" : specifier.substring(name.length() + 1);
            } else {
                continue;
            }
            if (from == null) {
                continue;
            }
            String module = from.endsWith(".js") ? from.substring(0, from.length() - ".js".length()) : from;
            for (String candidate : List.of(module + ".ts", module + DECLARATION_ENDING, module.isEmpty() ? "index.ts" : module + "/index.ts", module.isEmpty() ? "index.d.ts" : module + "/index.d.ts", module)) {
                if (known.contains(candidate)) {
                    imported.add(candidate);
                }
            }
        }
        return imported;
    }

    // A path without its dots, or null where it leaves the source directory
    private static @Nullable String normalize(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/", -1)) {
            if (segment.equals("..")) {
                if (segments.isEmpty()) {
                    return null;
                }
                segments.remove(segments.size() - 1);
            } else if (!segment.isEmpty() && !segment.equals(".")) {
                segments.add(segment);
            }
        }
        return String.join("/", segments);
    }

    // The modules the compiler returned, by the path of their source below the source directory
    private Map<String, TypeScriptModel.Module> byPath(List<TypeScriptModel.Module> modules) {
        Path sourceRoot = project.resolve(TypeScriptCompiler.SOURCE_DIRECTORY);
        Map<String, TypeScriptModel.Module> byPath = new LinkedHashMap<>();
        for (TypeScriptModel.Module module : modules) {
            byPath.put(sourceRoot.relativize(Path.of(module.fileName())).toString().replace(File.separatorChar, '/'), module);
        }
        return byPath;
    }

    private void report(TypeScriptCompilationException e) {
        e.getErrors().forEach(error -> messages.accept(TypeScriptCompile.located(error, project, compile.sourceDirectories())));
    }

    private static String digest(String text) {
        return TypeScriptCompile.digest(text);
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

    /**
     * Moves a directory to where there is none: as one rename, or file by file where the two are not on the same
     * file system, which a rename does not cross.
     *
     * @param from The directory
     * @param to Where it goes
     * @throws IOException If a file cannot be moved
     */
    static void moveTree(Path from, Path to) throws IOException {
        try {
            Files.move(from, to);
        } catch (FileAlreadyExistsException e) {
            throw e;
        } catch (IOException e) {
            copyTree(from, to);
            deleteRecursively(from);
        }
    }

    /**
     * @param from A directory
     * @param to Where its files are copied to, by their path in the directory
     * @throws IOException If a file cannot be copied
     */
    static void copyTree(Path from, Path to) throws IOException {
        Files.createDirectories(to);
        for (String file : relativeFiles(from)) {
            Path target = to.resolve(file);
            Files.createDirectories(target.getParent());
            Files.copy(from.resolve(file), target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /**
     * What a compilation left for the next.
     *
     * @param record The record
     * @param models The model of every source, by its path
     * @param declarations What is kept of each source for those that import it, by its path
     * @param keys The path those are imported by, by the path of the source
     * @param stamp What tells the file of the record apart, where a session holds this
     */
    private record Kept(TypeScriptIncrementalRecord record, Map<String, TypeScriptModel.Module> models, Map<String, String> declarations, Map<String, String> keys, String stamp) {
    }

    /**
     * The Java types that were written for the sources, each with the source it was written for. A file of the
     * output that is named after one of them belongs to that source: the class {@code Book}, its bean definition
     * {@code $Book$Definition}, a class nested in it, and the entry of an index that is named by one of these.
     */
    static final class Owners {
        // by package, the simple names without a dollar at their start, each with who it belongs to
        private final Map<String, Map<String, String>> byPackage = new HashMap<>();

        void add(String javaType, String owner) {
            int dot = javaType.lastIndexOf('.');
            byPackage.computeIfAbsent(dot < 0 ? "" : javaType.substring(0, dot), ignored -> new HashMap<>()).put(stripped(javaType.substring(dot + 1)), owner);
        }

        @Nullable String of(String name) {
            int dot = name.lastIndexOf('.');
            String packageName = dot < 0 ? "" : name.substring(0, dot);
            String simple = name.substring(dot + 1);
            int record = simple.indexOf(TYPE_HIERARCHY);
            if (record >= 0) {
                // the record of the hierarchy of a type, which is named after the class that imports the type and is
                // in its package, or in a package below it that is named after the package of the type
                int below = packageName.indexOf(".$$");
                Map<String, String> names = byPackage.get(below < 0 ? packageName : packageName.substring(0, below));
                return names == null ? null : names.get(stripped(simple.substring(record + TYPE_HIERARCHY.length())));
            }
            Map<String, String> names = byPackage.get(packageName);
            if (names == null) {
                return null;
            }
            String rest = stripped(simple);
            String owner = names.get(rest);
            // the longest name the file is named after, so that BookStore is not taken for Book
            for (int dollar = rest.lastIndexOf('$'); owner == null && dollar > 0; dollar = rest.lastIndexOf('$', dollar - 1)) {
                owner = names.get(rest.substring(0, dollar));
            }
            return owner;
        }

        private static String stripped(String simple) {
            int start = 0;
            while (start < simple.length() - 1 && simple.charAt(start) == '$') {
                start++;
            }
            return simple.substring(start);
        }
    }
}
