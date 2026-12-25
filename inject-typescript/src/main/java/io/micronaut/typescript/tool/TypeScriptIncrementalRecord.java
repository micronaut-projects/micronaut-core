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
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModelFile;
import io.micronaut.typescript.processing.TypeScriptIncrement;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a compilation that keeps its output leaves in its work directory for the next one: what the output was
 * written from, and which of its files were written for which source. The next compilation compiles the sources
 * that are not what they were, and replaces their files.
 *
 * <p>The record is a text file of lines, each a word and what it says. It is written last, and removed before the
 * output is changed: an output that was left half changed has no record, and is written again whole.</p>
 */
@Internal
final class TypeScriptIncrementalRecord {

    private static final String CONFIGURATION_PREFIX = "configuration ";
    private static final String FILE = "incremental.record";
    private static final String MODEL = "incremental.model.json";
    // the form of the file: a record of another form says nothing
    private static final String HEADER = "micronaut-typescript-incremental 3";

    private final String configuration;
    private final Map<String, Source> sources = new LinkedHashMap<>();
    private final Map<String, Set<String>> aggregates = new LinkedHashMap<>();
    private final Set<String> visited = new TreeSet<>();
    private final Set<String> unowned = new TreeSet<>();
    private final Set<String> libraryOutputs = new TreeSet<>();
    private final Map<String, String> libraryStubs = new java.util.TreeMap<>();

    TypeScriptIncrementalRecord(String configuration) {
        this.configuration = configuration;
    }

    /**
     * @return A digest of what the sources were compiled with: the compiler, the class path, the options
     */
    String configuration() {
        return configuration;
    }

    /**
     * @return The sources the output was written from, by their path below the source directory
     */
    Map<String, Source> sources() {
        return sources;
    }

    /**
     * @return The files written from every source, by what they are
     */
    Map<String, Set<String>> aggregates() {
        return aggregates;
    }

    /**
     * @return The files the visitors wrote from the classes of every source, which belong to no source
     */
    Set<String> visited() {
        return visited;
    }

    /**
     * @return The files a processor wrote without saying what for, which any of the sources may have been
     */
    Set<String> unowned() {
        return unowned;
    }

    /**
     * @return The files written for types of the sources compiled before, which these sources were the first to name
     *     in a signature
     */
    Set<String> libraryOutputs() {
        return libraryOutputs;
    }

    /**
     * @return The Java types written for those, each with the qualified name of the type it was written for
     */
    Map<String, String> libraryStubs() {
        return libraryStubs;
    }

    /**
     * @param work The work directory of the compilation
     * @return The record it holds, or null where it holds none that this build reads
     */
    static @Nullable TypeScriptIncrementalRecord read(Path work) {
        Path file = work.resolve(FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            if (lines.size() < 2 || !lines.get(0).equals(HEADER) || !lines.get(1).startsWith(CONFIGURATION_PREFIX)) {
                return null;
            }
            TypeScriptIncrementalRecord record = new TypeScriptIncrementalRecord(lines.get(1).substring(CONFIGURATION_PREFIX.length()));
            Source source = null;
            List<Set<String>> facts = List.of();
            for (String line : lines.subList(2, lines.size())) {
                int space = line.indexOf(' ');
                if (space < 0) {
                    continue;
                }
                String word = line.substring(0, space);
                String value = line.substring(space + 1);
                switch (word) {
                    case "aggregate" -> {
                        int end = value.indexOf(' ');
                        record.aggregates.computeIfAbsent(value.substring(0, end), ignored -> new TreeSet<>()).add(value.substring(end + 1));
                    }
                    case "visited" -> record.visited.add(value);
                    case "unowned" -> record.unowned.add(value);
                    case "library-output" -> record.libraryOutputs.add(value);
                    case "library-stub" -> {
                        int end = value.indexOf(' ');
                        record.libraryStubs.put(value.substring(0, end), value.substring(end + 1));
                    }
                    case "source" -> {
                        facts = List.of(new TreeSet<>(), new TreeSet<>(), new TreeSet<>(), new TreeSet<>());
                        source = new Source("", "", new TreeSet<>(), new TypeScriptIncrement.Facts(facts.get(0), facts.get(1), facts.get(2), facts.get(3)));
                        record.sources.put(value, source);
                    }
                    default -> {
                        if (source == null) {
                            return null;
                        }
                        switch (word) {
                            case "hash" -> source.hash = value;
                            case "signature" -> source.signature = value;
                            case "output" -> source.outputs.add(value);
                            case "stub" -> facts.get(0).add(value);
                            case "viewed" -> facts.get(1).add(value);
                            case "import" -> facts.get(2).add(value);
                            case "member" -> facts.get(3).add(value);
                            default -> {
                                // a word of a later release of this form
                            }
                        }
                    }
                }
            }
            return record;
        } catch (IOException | RuntimeException e) {
            // a record that cannot be read says nothing, and the sources are compiled as if there were none
            return null;
        }
    }

    /**
     * @param work The work directory of the compilation
     * @return The model of every source of the record, by the path of the source. The output keeps the model of
     *     the sources others import from, and this the model of all: a test file is compiled like any other
     * @throws IOException If the model cannot be read
     */
    static Map<String, TypeScriptModel.Module> models(Path work) throws IOException {
        Path file = work.resolve(MODEL);
        return Files.isRegularFile(file) ? TypeScriptModelFile.read(Files.readString(file)) : Map.of();
    }

    /**
     * @param work The work directory of the compilation
     * @return What tells the file of the record from another that was written since: its time and its size, or null
     *     where there is none
     */
    static @Nullable String stamp(Path work) {
        Path file = work.resolve(FILE);
        try {
            return Files.isRegularFile(file) ? Files.getLastModifiedTime(file).toMillis() + " " + Files.size(file) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Removes the record, before the output it describes is changed.
     *
     * @param work The work directory of the compilation
     * @throws IOException If it cannot be removed
     */
    static void remove(Path work) throws IOException {
        Files.deleteIfExists(work.resolve(FILE));
    }

    /**
     * Writes the record, once the output is what it describes.
     *
     * @param work The work directory of the compilation
     * @param models The model of every source, by the path of the source
     * @throws IOException If it cannot be written
     */
    void write(Path work, Map<String, TypeScriptModel.Module> models) throws IOException {
        Files.createDirectories(work);
        Files.writeString(work.resolve(MODEL), TypeScriptModelFile.write(models));
        List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        lines.add(CONFIGURATION_PREFIX + configuration);
        aggregates.forEach((kind, files) -> files.forEach(file -> lines.add("aggregate " + kind + " " + file)));
        visited.forEach(file -> lines.add("visited " + file));
        unowned.forEach(file -> lines.add("unowned " + file));
        libraryOutputs.forEach(file -> lines.add("library-output " + file));
        libraryStubs.forEach((javaType, type) -> lines.add("library-stub " + javaType + " " + type));
        sources.forEach((path, source) -> {
            lines.add("source " + path);
            lines.add("hash " + source.hash);
            lines.add("signature " + source.signature);
            source.outputs.forEach(file -> lines.add("output " + file));
            new TreeSet<>(source.facts.stubs()).forEach(name -> lines.add("stub " + name));
            new TreeSet<>(source.facts.viewed()).forEach(name -> lines.add("viewed " + name));
            new TreeSet<>(source.facts.imports()).forEach(name -> lines.add("import " + name));
            new TreeSet<>(source.facts.members()).forEach(name -> lines.add("member " + name));
        });
        Path file = work.resolve(FILE);
        Path written = work.resolve(FILE + ".new");
        Files.write(written, lines, StandardCharsets.UTF_8);
        Files.move(written, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * A source the output was written from.
     */
    static final class Source {
        // a digest of the text of the source
        String hash;
        // a digest of what the source declares: its declarations and its model, without the lines they are on
        String signature;
        // the files written for it, by their path below the output
        final Set<String> outputs;
        // what the processor left of it
        TypeScriptIncrement.Facts facts;

        Source(String hash, String signature, Set<String> outputs, TypeScriptIncrement.Facts facts) {
            this.hash = hash;
            this.signature = signature;
            this.outputs = outputs;
            this.facts = facts;
        }
    }
}
