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
package io.micronaut.context.typescript;

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Engine;
import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Which lines of the TypeScript sources an application ran. The coverage tool of GraalVM counts the lines of the
 * JavaScript an engine runs, and writes them when the engine closes; what it wrote is read here and written again for
 * the lines of the sources the JavaScript was emitted for, by the tables the build wrote beside the modules. A module
 * that has no table, as one of an npm package or of the run time, is left out.
 *
 * <p>Each engine writes a report of its own into the directory, in the LCOV format, with the sources by their path
 * below the source directory. Whoever asked for them adds them up: a run of tests has an application, and so an
 * engine, for each test file.</p>
 */
@Internal
final class JsCoverage {

    private static final String SOURCE_FILE = "SF:";
    private static final String FUNCTION = "FN:";
    private static final String FUNCTION_DATA = "FNDA:";
    private static final String LINE_DATA = "DA:";
    private static final String END_OF_RECORD = "end_of_record";

    private final Path directory;
    private final Path raw;

    private JsCoverage(Path directory, Path raw) {
        this.directory = directory;
        this.raw = raw;
    }

    /**
     * @param directory The directory the reports are written into, or null where none is asked for
     * @return What has an engine count its lines and writes its report, or null
     */
    static @Nullable JsCoverage in(@Nullable String directory) {
        if (directory == null) {
            return null;
        }
        try {
            Path reports = Files.createDirectories(Path.of(directory).toAbsolutePath().normalize());
            // what the tool writes for the lines of the JavaScript, which is read and removed once the engine closed
            return new JsCoverage(reports, Files.createTempFile(reports, "engine-", ".javascript"));
        } catch (IOException e) {
            throw new UncheckedIOException("The directory of the coverage reports, [" + JsConfiguration.PREFIX + ".coverage], cannot be written: " + directory, e);
        }
    }

    /**
     * @param builder The builder of an engine
     * @return The engine, which counts the lines it runs
     */
    Engine build(Engine.Builder builder) {
        try {
            // the tool says on the output of the engine where it writes, once for each engine: a line for each test file
            return builder.out(new WithoutNotice(System.out)).option("coverage", "true").option("coverage.Output", "lcov").option("coverage.OutputFile", raw.toString()).build();
        } catch (IllegalArgumentException e) {
            discard();
            String message = String.valueOf(e.getMessage());
            if (!message.contains("coverage")) {
                // another option of the engine, which whoever set it reports
                throw e;
            }
            // the engine knows no such option where the tool is not there
            throw new IllegalStateException("The lines the application runs cannot be counted as [" + JsConfiguration.PREFIX + ".coverage] asks: " + message
                + (message.contains("Could not find option") ? ". The coverage tool of GraalVM, org.graalvm.tools:coverage-tool, has to be on the class path" : ""), e);
        }
    }

    /**
     * Writes the report of an engine that closed.
     *
     * @param lines Gives the table of the lines of a module by its path, or null for a module that has none
     * @param modules Gives a module as it was emitted by its path, or null
     * @return The report, or null where the engine ran no line of a TypeScript source
     */
    @Nullable Path write(Function<String, @Nullable JsSourceLines> lines, Function<String, @Nullable String> modules) {
        try {
            if (!Files.isRegularFile(raw)) {
                return null;
            }
            String report = typeScript(Files.readString(raw), lines, modules);
            if (report.isEmpty()) {
                return null;
            }
            Path written = Files.createTempFile(directory, "coverage-", ".info");
            Files.writeString(written, report);
            return written;
        } catch (IOException e) {
            throw new UncheckedIOException("The coverage report of the application cannot be written into " + directory, e);
        } finally {
            discard();
        }
    }

    // Removes the file the tool writes, where no report is written of it
    void discard() {
        try {
            Files.deleteIfExists(raw);
        } catch (IOException e) {
            // what is left is a file of the directory that is no report
        }
    }

    /**
     * @param javaScript A report of the lines of modules, in the LCOV format
     * @param lines Gives the table of the lines of a module by its path, or null for a module that has none
     * @param modules Gives a module as it was emitted by its path, or null
     * @return The report of the lines of the TypeScript sources of those modules. A line of a source is run where
     *     any line of the JavaScript emitted for it is, and counted as often as the one that ran most. A method
     *     whose body says that something else provides it, {@code return provided()}, is none of the report: a
     *     repository of Micronaut Data is written so, and its body never runs.
     */
    // the table is there with the source, which NullAway does not see: it is asked for both
    @SuppressWarnings("ConstantValue")
    static String typeScript(String javaScript, Function<String, @Nullable JsSourceLines> lines, Function<String, @Nullable String> modules) {
        // a source may have been loaded as more than one module of the report: its lines are added up
        Map<String, Source> sources = new TreeMap<>();
        Source current = null;
        JsSourceLines table = null;
        Provided provided = Provided.NONE;
        // The functions of a record: those of one name are told apart within the record by the order they come in,
        // the n-th FN of a name and its n-th FNDA being one function. Records are then added up by the line of the
        // source a function is declared at and its name, as two modules of one source may list them in other orders
        Record record = new Record();
        for (String line : javaScript.split("\\R")) {
            if (line.startsWith(SOURCE_FILE)) {
                record.addTo(current);
                String path = line.substring(SOURCE_FILE.length()).strip();
                table = lines.apply(path);
                current = table == null ? null : sources.computeIfAbsent(table.source(), source -> new Source());
                provided = table == null ? Provided.NONE : Provided.in(modules.apply(path));
            } else if (line.equals(END_OF_RECORD)) {
                record.addTo(current);
                current = null;
                table = null;
            } else if (current != null && table != null) {
                if (line.startsWith(LINE_DATA)) {
                    int comma = line.indexOf(',');
                    long count = Long.parseLong(line, comma + 1, line.length(), 10);
                    int emitted = Integer.parseInt(line, LINE_DATA.length(), comma, 10);
                    if (provided.body(emitted)) {
                        continue;
                    }
                    for (int source : table.sources(emitted)) {
                        current.lines.merge(source, count, Math::max);
                    }
                } else if (line.startsWith(FUNCTION_DATA)) {
                    int comma = line.indexOf(',');
                    if (line.startsWith(":", comma + 1)) {
                        continue;
                    }
                    record.called(line.substring(comma + 1), Long.parseLong(line, FUNCTION_DATA.length(), comma, 10));
                } else if (line.startsWith(FUNCTION)) {
                    int comma = line.indexOf(',');
                    int emitted = Integer.parseInt(line, FUNCTION.length(), comma, 10);
                    int[] declared = table.sources(emitted);
                    // what the engine names with a colon is none a source declares: the body of a module, an initializer
                    if (line.startsWith(":", comma + 1)) {
                        continue;
                    }
                    // counted where it is left out as well, so that the calls of the next of its name are its own
                    record.declared(line.substring(comma + 1), emitted, declared.length > 0 && !provided.method(emitted) ? declared[0] : 0);
                }
            }
        }
        record.addTo(current);
        StringBuilder report = new StringBuilder();
        sources.forEach((source, counted) -> {
            if (counted.lines.isEmpty()) {
                return;
            }
            report.append("TN:\n").append(SOURCE_FILE).append(source).append('\n');
            // a function the build wrote, which is at no line of the source, is none of the source's
            counted.functions.keySet().forEach(function -> report.append(FUNCTION).append(function.line()).append(',').append(function.written()).append('\n'));
            long called = 0;
            for (Map.Entry<Declaration, Long> function : counted.functions.entrySet()) {
                called += function.getValue() > 0 ? 1 : 0;
                report.append(FUNCTION_DATA).append(function.getValue()).append(',').append(function.getKey().written()).append('\n');
            }
            report.append("FNF:").append(counted.functions.size()).append('\n').append("FNH:").append(called).append('\n');
            counted.lines.forEach((line, count) -> report.append(LINE_DATA).append(line).append(',').append(count).append('\n'));
            report.append("LF:").append(counted.lines.size()).append('\n')
                .append("LH:").append(counted.lines.values().stream().filter(count -> count > 0).count()).append('\n')
                .append(END_OF_RECORD).append('\n');
        });
        return report.toString();
    }

    // The lines of a module that are the whole body of a method something else provides
    private record Provided(java.util.Set<Integer> bodies) {
        static final Provided NONE = new Provided(java.util.Set.of());
        private static final java.util.regex.Pattern BODY = java.util.regex.Pattern.compile("return provided\\(\\);?");

        static Provided in(@Nullable String module) {
            if (module == null || !module.contains("provided()")) {
                return NONE;
            }
            String[] lines = module.split("\\R", -1);
            java.util.Set<Integer> bodies = new java.util.HashSet<>();
            for (int i = 1; i + 1 < lines.length; i++) {
                // the statement alone between the line that opens the method and the one that closes it
                if (BODY.matcher(lines[i].strip()).matches() && lines[i - 1].stripTrailing().endsWith("{") && lines[i + 1].strip().equals("}")) {
                    bodies.add(i + 1);
                }
            }
            return bodies.isEmpty() ? NONE : new Provided(bodies);
        }

        // whether a line, counted from one, is such a body
        boolean body(int line) {
            return bodies.contains(line);
        }

        // whether the method that starts at a line has such a body
        boolean method(int line) {
            return bodies.contains(line + 1);
        }
    }

    // The output of an engine without the line in which the coverage tool says where it writes
    private static final class WithoutNotice extends OutputStream {
        private static final String NOTICE = "Printing output to ";
        private final OutputStream out;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        WithoutNotice(OutputStream out) {
            this.out = out;
        }

        @Override
        public synchronized void write(int b) throws IOException {
            line.write(b);
            if (b == '\n') {
                end();
            }
        }

        @Override
        public synchronized void flush() throws IOException {
            // what is no whole line yet is written with the rest of its line
            out.flush();
        }

        @Override
        public synchronized void close() throws IOException {
            end();
            out.flush();
        }

        private void end() throws IOException {
            if (!line.toString(StandardCharsets.UTF_8).startsWith(NOTICE)) {
                line.writeTo(out);
            }
            line.reset();
        }
    }

    private static final class Source {
        final Map<Integer, Long> lines = new TreeMap<>();
        // the functions declared in the source, by line and name, with how often the one called most often was
        final Map<Declaration, Long> functions = new LinkedHashMap<>();
    }

    // A function a source declares: at a line, with a name, and how many of that name came before it at the line,
    // as two classes written on one line may each have a method of the name
    private record Declaration(int line, String name, int before) {

        // The name it is written with: its name with its line, and with its place at the line after the first, so
        // that each is a function of its own in the reports of every engine, which are added up by name
        String written() {
            return name + '@' + line + (before > 0 ? "." + (before + 1) : "");
        }
    }

    // The functions of one record of the report of the JavaScript, until it ends
    private static final class Record {
        // the n-th of a name, with the line of the module and the line of the source it is declared at, the latter 0
        // where it is none of the report
        private final Map<String, List<int[]>> declared = new LinkedHashMap<>();
        private final Map<String, List<Long>> called = new HashMap<>();

        void declared(String name, int emitted, int line) {
            declared.computeIfAbsent(name, n -> new ArrayList<>()).add(new int[] {emitted, line});
        }

        void called(String name, long count) {
            called.computeIfAbsent(name, n -> new ArrayList<>()).add(count);
        }

        // Adds the functions of the record to the source it is of, and begins the next record
        void addTo(@Nullable Source source) {
            if (source != null) {
                declared.forEach((name, lines) -> {
                    List<Long> counts = called.getOrDefault(name, List.of());
                    // the functions of the name at a line of the source, each with its line of the module and calls
                    Map<Integer, List<long[]>> atLine = new LinkedHashMap<>();
                    for (int i = 0; i < lines.size(); i++) {
                        int[] declaredAt = lines.get(i);
                        if (declaredAt[1] > 0) {
                            atLine.computeIfAbsent(declaredAt[1], l -> new ArrayList<>()).add(new long[] {declaredAt[0], i < counts.size() ? counts.get(i) : 0L});
                        }
                    }
                    // those at one line are told apart by where the module has them, which is the order of the source
                    // in every module emitted for it, whatever order a record lists them in
                    atLine.forEach((line, functions) -> {
                        functions.sort(Comparator.comparingLong(function -> function[0]));
                        for (int before = 0; before < functions.size(); before++) {
                            source.functions.merge(new Declaration(line, name, before), functions.get(before)[1], Math::max);
                        }
                    });
                });
            }
            declared.clear();
            called.clear();
        }
    }
}
