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
package io.micronaut.typescript.typings;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import io.micronaut.core.annotation.Experimental;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.ProviderNotFoundException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads the documentation comments of Java sources, for the declarations {@link JavaApiTypings} writes. The sources
 * are only parsed, by the Java compiler, so nothing they depend on has to be present.
 */
@Experimental
public final class JavadocReader {

    private static final Pattern BLOCK_TAGS = Pattern.compile("(?s)(^|\\n)\\s*@\\w+.*");
    private static final Pattern INLINE_TAG = Pattern.compile("\\{@\\w+\\s+([^}]*)}");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern TYPE_ARGUMENTS = Pattern.compile("<[^<>]*>");
    private static final Pattern TYPE_ANNOTATION = Pattern.compile("@[\\w.]+(\\([^)]*\\))?\\s*");
    private static final int MAX_LENGTH = 400;
    // a documented function that is declared several times over: an annotation, which is applied in more than one form
    private static final Pattern DOCUMENTED_FUNCTION = Pattern.compile("(?m)^( *)(/\\*\\* .* \\*/)\\n\\1export function (\\w+)\\b.*\\n(?:\\1export function \\3\\b.*\\n)+");

    private JavadocReader() {
    }

    /**
     * @param sourceRoots The directories Java packages start in, and jars of sources
     * @param packages Selects the packages to read
     * @return For each documented type, by its name with nested types separated by dots, the description of the
     *     type under the empty key. A documented method is kept under three keys: its parameter types, see
     *     {@link #signatureKey}, its number of parameters, see {@link #arityKey}, and its name. Of overloads, the first
     *     keeps a key they share. The declarations look an overload up by those keys in that order (BL27)
     * @throws IOException If a source cannot be read
     */
    public static Map<String, Map<String, String>> read(List<Path> sourceRoots, Predicate<String> packages) throws IOException {
        List<FileSystem> archives = new ArrayList<>();
        try {
            List<Path> sources = new ArrayList<>();
            for (Path given : sourceRoots) {
                Path root = given;
                if (Files.isRegularFile(given)) {
                    // a jar of sources, as a library publishes one beside its classes
                    try {
                        FileSystem archive = FileSystems.newFileSystem(given);
                        archives.add(archive);
                        root = archive.getPath("/");
                    } catch (IOException | ProviderNotFoundException e) {
                        continue;
                    }
                } else if (!Files.isDirectory(given)) {
                    continue;
                }
                Path start = root;
                try (Stream<Path> files = Files.walk(start)) {
                    files.filter(file -> file.toString().endsWith(".java") && file.getParent() != null)
                        .filter(file -> packages.test(start.relativize(file.getParent()).toString().replace(file.getFileSystem().getSeparator(), ".")))
                        .forEach(sources::add);
                }
            }
            return parse(sources);
        } finally {
            for (FileSystem archive : archives) {
                archive.close();
            }
        }
    }

    private static Map<String, Map<String, String>> parse(List<Path> sources) throws IOException {
        Map<String, Map<String, String>> documentation = new HashMap<>();
        if (sources.isEmpty()) {
            return documentation;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            Iterable<? extends JavaFileObject> units = files.getJavaFileObjectsFromPaths(sources);
            JavacTask task = (JavacTask) compiler.getTask(null, files, diagnostic -> { }, List.of("-proc:none"), null, units);
            DocTrees docTrees = DocTrees.instance(task);
            for (CompilationUnitTree unit : task.parse()) {
                String packageName = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
                new TreePathScanner<Void, Void>() {
                    private final Deque<String> types = new ArrayDeque<>();

                    @Override
                    public Void visitClass(ClassTree node, Void unused) {
                        if (node.getSimpleName().isEmpty()) {
                            return null;
                        }
                        types.addLast(node.getSimpleName().toString());
                        remember("", docTrees.getDocComment(getCurrentPath()));
                        super.visitClass(node, unused);
                        types.removeLast();
                        return null;
                    }

                    @Override
                    public Void visitMethod(MethodTree node, Void unused) {
                        String name = node.getName().toString();
                        String comment = docTrees.getDocComment(getCurrentPath());
                        List<String> parameters = new ArrayList<>();
                        for (VariableTree parameter : node.getParameters()) {
                            parameters.add(erased(parameter.getType().toString()));
                        }
                        remember(signatureKey(name, parameters), comment);
                        remember(arityKey(name, parameters.size()), comment);
                        remember(name, comment);
                        return null;
                    }

                    private void remember(String member, String comment) {
                        String text = comment == null ? "" : describe(comment);
                        if (!text.isEmpty() && !types.isEmpty()) {
                            documentation.computeIfAbsent(packageName + "." + String.join(".", types), ignored -> new HashMap<>()).putIfAbsent(member, text);
                        }
                    }
                }.scan(unit, null);
            }
        }
        return documentation;
    }

    /**
     * Gives each declaration of a function the documentation its first one has. An annotation is declared as a
     * function once for each form it is applied in, and an editor shows the documentation of the form that is used.
     *
     * @param declarations The declarations of a module
     * @return The declarations, each form of a documented function with its documentation
     */
    public static String overloads(CharSequence declarations) {
        Matcher documented = DOCUMENTED_FUNCTION.matcher(declarations);
        StringBuilder all = new StringBuilder();
        while (documented.find()) {
            String comment = documented.group(1) + documented.group(2) + "\n";
            String[] lines = documented.group().split("\n");
            StringBuilder each = new StringBuilder(comment).append(lines[1]).append('\n');
            for (int i = 2; i < lines.length; i++) {
                each.append(comment).append(lines[i]).append('\n');
            }
            documented.appendReplacement(all, Matcher.quoteReplacement(each.toString()));
        }
        return documented.appendTail(all).toString();
    }

    /**
     * @param method The name of a method
     * @param parameters The simple names of the erased types of its parameters, an array type with {@code []}
     * @return The key the documentation of that overload is kept under
     */
    public static String signatureKey(String method, List<String> parameters) {
        return method + "(" + String.join(",", parameters) + ")";
    }

    /**
     * @param method The name of a method
     * @param parameterCount How many parameters the overload takes
     * @return The key the documentation of the first overload with that many parameters is kept under
     */
    public static String arityKey(String method, int parameterCount) {
        return method + "/" + parameterCount;
    }

    // The simple name of a type as the source writes it, erased: List<String> is List, String... is String[]
    private static String erased(String type) {
        String text = TYPE_ANNOTATION.matcher(type).replaceAll("");
        for (String previous = ""; !previous.equals(text);) {
            previous = text;
            text = TYPE_ARGUMENTS.matcher(text).replaceAll("");
        }
        text = text.replace("...", "[]").replace(" ", "");
        int dims = text.indexOf('[');
        String base = dims < 0 ? text : text.substring(0, dims);
        return base.substring(base.lastIndexOf('.') + 1) + (dims < 0 ? "" : text.substring(dims));
    }

    private static String describe(String comment) {
        String text = BLOCK_TAGS.matcher(comment).replaceFirst("");
        text = INLINE_TAG.matcher(text).replaceAll("$1");
        text = HTML_TAG.matcher(text).replaceAll(" ");
        text = WHITESPACE.matcher(text).replaceAll(" ").strip();
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH).strip() + "…" : text;
    }
}
