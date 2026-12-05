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

import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The tests written in TypeScript that a change of TypeScript sources affects.
 *
 * <p>A test written in Java is followed from a changed class by the references of the class files. A test written
 * in TypeScript is a class too, the one the build writes for its file or for its class, but that class reaches the
 * application through a module, and nothing in a class file says what a module imports. So the sources are read: a
 * test is affected by a change of a source that its own source reaches through its imports, those of types included,
 * since a bean is handed to a class by the type the class names.</p>
 *
 * <p>Imports do not say everything. A test that calls the application from outside, through its server, an HTTP
 * client, its context or {@code fetch}, depends on all of it, and is affected by every change of the application. A
 * source among the tests that is no test, as a bean that stands in for one of the application, is part of the
 * application of every test, and a change of it affects them all. What remains unseen is what Java's class
 * references do not see either: a bean that is found by an interface it implements, a filter, a listener.</p>
 */
final class TypeScriptAffectedTests {

    private static final List<String> EXTENSIONS = List.of(".ts", ".mts", ".tsx");
    private static final List<String> TEST_SUFFIXES = List.of(".test.ts", ".spec.ts");
    // a specifier a source imports from: after from, import, import( and require(, and what Vitest is told to mock or
    // to import as it is: vi.mock(, vi.importActual( and their companions, with type arguments or without
    private static final Pattern IMPORT = Pattern.compile("(?:\\bfrom|\\bimport|\\brequire\\s*\\("
        + "|\\bvi\\s*\\.\\s*(?:mock|doMock|unmock|doUnmock|importActual|importMock)\\s*(?:<[^\\n]*?>)?\\s*\\()\\s*\\(?\\s*[\"']([^\"'\\n]+)[\"']");
    private static final Pattern CLASS = Pattern.compile("\\bclass\\s+([A-Za-z_$][\\w$]*)");
    // what calls the application from outside: its server, an HTTP client and fetch, and its context
    private static final Pattern OUTSIDE = Pattern.compile("[\"']java:io\\.micronaut\\.(?:http\\.client|runtime\\.server)[.\\w]*[\"']");
    private static final Pattern FETCH = Pattern.compile("\\bfetch\\s*\\(");
    private static final Pattern CONTEXT_PACKAGE = Pattern.compile("[\"']java:io\\.micronaut\\.context[\"']");
    private static final Pattern CONTEXT = Pattern.compile("\\b(?:ApplicationContext|BeanContext|BeanLocator)\\b");
    // where the build keeps the module of a source, in a class output
    private static final String MODULES = "META-INF/micronaut/typescript/modules/";
    private static final Pattern JUNIT_TEST = Pattern.compile("@(?:Test|ParameterizedTest|RepeatedTest|TestFactory|MicronautTest)\\b");
    // the names a class of tests written with the annotations of JUnit is given, as a build finds the classes of tests
    private static final Pattern TEST_CLASS_NAME = Pattern.compile("^(?:Test.*|.*(?:Test|Tests|TestCase|Spec))\\.(?:ts|mts|tsx)$");

    private final List<Path> applicationRoots;
    private final List<Path> testRoots;
    private final Map<String, @Nullable Source> sources = new HashMap<>();

    private TypeScriptAffectedTests(List<Path> applicationRoots, List<Path> testRoots) {
        this.applicationRoots = applicationRoots;
        this.testRoots = testRoots;
    }

    /**
     * @param applicationRoots The directories of the TypeScript sources of the application
     * @param testRoots The directories of the TypeScript sources of the tests
     * @param changedApplication The sources of the application that changed or were deleted
     * @param changedTests The sources of the tests that changed or were deleted
     * @param changedOutputs The files of the class outputs that changed or were removed, by their names there: a
     *     module among them is one whose source changed, also where another process compiled it
     * @param otherChanged Whether a source of the application in another language changed, which a test written in
     *     TypeScript may reach in ways the sources do not show
     * @return The names the classes of the affected tests may have: for a test file the class named after it, and
     *     for each class a source declares the class of that name, in the package the directory of the source is
     */
    static Set<String> of(List<Path> applicationRoots, List<Path> testRoots, Set<Path> changedApplication, Set<Path> changedTests, Set<String> changedOutputs,
                          boolean otherChanged) {
        Set<String> names = new LinkedHashSet<>();
        Set<String> modules = new LinkedHashSet<>();
        for (String output : changedOutputs) {
            if (output.startsWith(MODULES) && output.endsWith(".js")) {
                modules.add(output.substring(MODULES.length(), output.length() - ".js".length()) + ".ts");
            }
        }
        if (testRoots.isEmpty() || changedApplication.isEmpty() && changedTests.isEmpty() && modules.isEmpty() && !otherChanged) {
            return names;
        }
        TypeScriptAffectedTests graph = new TypeScriptAffectedTests(normalized(applicationRoots), normalized(testRoots));
        Set<String> changed = new LinkedHashSet<>();
        changedApplication.forEach(file -> graph.key(graph.applicationRoots, file, changed));
        for (String module : modules) {
            // a module of the application, unless it is one of a source of the tests
            if (graph.testRoots.stream().noneMatch(root -> Files.isRegularFile(root.resolve(module)))) {
                changed.add(module);
            }
        }
        boolean application = !changed.isEmpty() || otherChanged;
        changed.addAll(modules);
        boolean everything = otherChanged;
        for (Path file : changedTests) {
            String key = graph.key(graph.testRoots, file, changed);
            // a source among the tests that is no test is part of the application of each of them. One that was
            // deleted is read no more: it was a test where its name is one of a test, and has no class to run any more,
            // and the tests that imported it are affected by what they import
            everything |= key != null && !graph.isTest(key) && !(graph.source(key) == null && graph.isNamedAsTest(key));
        }
        try {
            for (Path root : graph.testRoots) {
                if (!Files.isDirectory(root)) {
                    continue;
                }
                try (Stream<Path> files = Files.walk(root)) {
                    for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                        String key = slashed(root.relativize(file));
                        if (EXTENSIONS.stream().noneMatch(key::endsWith) || key.endsWith(".d.ts") || !graph.isTest(key)) {
                            continue;
                        }
                        if (everything || graph.affected(key, changed, application)) {
                            names.addAll(graph.classNames(key));
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // a test whose source is gone has no class any more, and one that was there before it changed is named too
        return names;
    }

    private static List<Path> normalized(List<Path> roots) {
        return roots.stream().map(root -> root.toAbsolutePath().normalize()).toList();
    }

    private static String slashed(Path path) {
        return path.toString().replace('\\', '/');
    }

    // The path of a source below its root, which is what an import names it by: the roots lie over one another
    private @Nullable String key(List<Path> roots, Path file, Set<String> into) {
        Path absolute = file.toAbsolutePath().normalize();
        for (Path root : roots) {
            if (absolute.startsWith(root)) {
                String key = slashed(root.relativize(absolute));
                into.add(key);
                return key;
            }
        }
        return null;
    }

    private boolean isTest(String key) {
        if (TEST_SUFFIXES.stream().anyMatch(key::endsWith)) {
            return true;
        }
        Source source = source(key);
        return source != null && source.junit;
    }

    // Whether a source that is read no more had the name of a class of tests
    private boolean isNamedAsTest(String key) {
        return !exists(key) && TEST_CLASS_NAME.matcher(key.substring(key.lastIndexOf('/') + 1)).matches();
    }

    // Whether a test reaches a source that changed, or reaches the application from outside while the application changed
    private boolean affected(String test, Set<String> changed, boolean application) {
        Set<String> reached = new LinkedHashSet<>(List.of(test));
        Deque<String> queue = new ArrayDeque<>(reached);
        while (!queue.isEmpty()) {
            String key = queue.poll();
            if (changed.contains(key)) {
                return true;
            }
            Source source = source(key);
            if (source == null) {
                continue;
            }
            if (application && source.outside) {
                return true;
            }
            for (String imported : source.imports) {
                if (changed.contains(imported)) {
                    // also a source that was deleted, which is read no more
                    return true;
                }
                if (reached.add(imported)) {
                    queue.add(imported);
                }
            }
        }
        return false;
    }

    private Set<String> classNames(String key) {
        Set<String> names = new LinkedHashSet<>();
        int slash = key.lastIndexOf('/');
        String packageName = slash < 0 ? "" : key.substring(0, slash).replace('/', '.') + ".";
        String file = key.substring(slash + 1);
        String base = file.substring(0, file.lastIndexOf('.'));
        // the class the build writes for a test file: greeter.test is greeter_test
        StringBuilder identifier = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            identifier.append(i == 0 ? Character.isJavaIdentifierStart(c) ? c : '_' : Character.isJavaIdentifierPart(c) ? c : '_');
        }
        // and a keyword followed by an underscore, as the build names it: a file do.test is do_test, one named for is for_
        names.add(packageName + identifier + (SourceVersion.isKeyword(identifier) ? "_" : ""));
        Source source = source(key);
        if (source != null) {
            source.classes.forEach(name -> names.add(packageName + name));
        }
        return names;
    }

    private @Nullable Source source(String key) {
        if (sources.containsKey(key)) {
            return sources.get(key);
        }
        Source read = null;
        for (List<Path> roots : List.of(testRoots, applicationRoots)) {
            for (Path root : roots) {
                Path file = root.resolve(key);
                if (read == null && Files.isRegularFile(file)) {
                    read = read(key, file);
                }
            }
        }
        sources.put(key, read);
        return read;
    }

    private Source read(String key, Path file) {
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            // a source that cannot be read is one that reaches everything
            return new Source(Set.of(), Set.of(), true, false);
        }
        // what the patterns find is code: a comment that names an annotation or an import says nothing, and neither does
        // a string, except one an import names
        String code = code(text, true);
        String bare = code(text, false);
        Set<String> imports = new LinkedHashSet<>();
        Matcher imported = IMPORT.matcher(code);
        int slash = key.lastIndexOf('/');
        Path directory = Path.of(slash < 0 ? "" : key.substring(0, slash));
        while (imported.find()) {
            String specifier = imported.group(1);
            // what a string says is no import: the word that imports, and the quote the specifier starts with, are code
            int quote = imported.start(1) - 1;
            if (bare.charAt(imported.start()) != code.charAt(imported.start()) || bare.charAt(quote) != code.charAt(quote) || !specifier.startsWith(".")) {
                continue;
            }
            Path named = directory.resolve(specifier).normalize();
            if (named.startsWith("..")) {
                continue;
            }
            String path = slashed(named).replaceFirst("\\.(?:js|mjs)$", "");
            // the directory of the roots themselves, as "." names it from a source directly below them, has its index
            String index = path.isEmpty() ? "index.ts" : path + "/index.ts";
            List<String> candidates = path.isEmpty() ? List.of(index) : List.of(path + ".ts", path + ".mts", path + ".tsx", index, path);
            for (String candidate : candidates) {
                if (exists(candidate)) {
                    imports.add(candidate);
                    break;
                }
                // a source that was deleted is still what the import names
                if (candidate.endsWith(".ts") && !candidate.endsWith("/index.ts")) {
                    imports.add(candidate);
                }
            }
        }
        Set<String> classes = new LinkedHashSet<>();
        Matcher declared = CLASS.matcher(bare);
        while (declared.find()) {
            classes.add(declared.group(1));
        }
        boolean outside = isString(OUTSIDE, code, bare) || FETCH.matcher(bare).find() || isString(CONTEXT_PACKAGE, code, bare) && CONTEXT.matcher(bare).find();
        return new Source(imports, classes, outside, JUNIT_TEST.matcher(bare).find());
    }

    // Whether the code has a string a pattern finds that starts with its quote: a quote inside another string is none
    private static boolean isString(Pattern pattern, String code, String bare) {
        Matcher matcher = pattern.matcher(code);
        while (matcher.find()) {
            if (bare.charAt(matcher.start()) == code.charAt(matcher.start())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The text of a source with its comments blanked out, and the contents of its strings and templates too unless
     * they are kept: what is left keeps the lines and columns of the text. What a template interpolates is code. A
     * regular expression literal is not told from a division, so one with a quote in it may hide what follows it on
     * its line.
     *
     * @param text The text of a source
     * @param strings Whether the contents of the strings are kept
     * @return The code of the source
     */
    static String code(String text, boolean strings) {
        StringBuilder code = new StringBuilder(text);
        scan(text, code, 0, strings, false);
        return code.toString();
    }

    // Scans the code from an index to the end of the text, or in an interpolation of a template to the brace that ends
    // it, and returns the index after what it scanned
    private static int scan(String text, StringBuilder code, int from, boolean strings, boolean interpolation) {
        int length = text.length();
        int depth = 0;
        int i = from;
        while (i < length) {
            char c = text.charAt(i);
            char next = i + 1 < length ? text.charAt(i + 1) : 0;
            if (c == '/' && next == '/') {
                int end = text.indexOf('\n', i);
                end = end < 0 ? length : end;
                blank(code, i, end);
                i = end;
            } else if (c == '/' && next == '*') {
                int end = text.indexOf("*/", i + 2);
                end = end < 0 ? length : end + 2;
                blank(code, i, end);
                i = end;
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < length && text.charAt(end) != c && text.charAt(end) != '\n') {
                    end += text.charAt(end) == '\\' ? 2 : 1;
                }
                end = Math.min(end, length);
                if (!strings) {
                    blank(code, i + 1, end);
                }
                i = end + 1;
            } else if (c == '`') {
                i = template(text, code, i, strings);
            } else if (interpolation && c == '{') {
                depth++;
                i++;
            } else if (interpolation && c == '}') {
                if (depth == 0) {
                    return i + 1;
                }
                depth--;
                i++;
            } else {
                i++;
            }
        }
        return length;
    }

    // Scans a template from its backtick: its text is blanked unless strings are kept, and what it interpolates is
    // scanned as code
    private static int template(String text, StringBuilder code, int start, boolean strings) {
        int length = text.length();
        int segment = start + 1;
        int i = segment;
        while (i < length) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == '`') {
                if (!strings) {
                    blank(code, segment, i);
                }
                return i + 1;
            } else if (c == '$' && i + 1 < length && text.charAt(i + 1) == '{') {
                if (!strings) {
                    blank(code, segment, i);
                }
                i = scan(text, code, i + 2, strings, true);
                segment = i;
            } else {
                i++;
            }
        }
        if (!strings) {
            blank(code, segment, length);
        }
        return length;
    }

    private static void blank(StringBuilder code, int from, int to) {
        for (int i = from; i < to; i++) {
            if (code.charAt(i) != '\n') {
                code.setCharAt(i, ' ');
            }
        }
    }

    private boolean exists(String key) {
        for (List<Path> roots : List.of(testRoots, applicationRoots)) {
            for (Path root : roots) {
                if (Files.isRegularFile(root.resolve(key))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * What is read of a source.
     *
     * @param imports The sources it imports from, by their paths below their roots
     * @param classes The classes it declares
     * @param outside Whether it calls the application from outside
     * @param junit Whether it has a test written with the annotations of JUnit
     */
    private record Source(Set<String> imports, Set<String> classes, boolean outside, boolean junit) {
    }
}
