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
import org.jspecify.annotations.Nullable;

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
 *
 * @since 5.4.0
 */
@Experimental
public final class JavadocReader {

    private static final Pattern BLOCK_TAGS = Pattern.compile("(?s)(^|\\n)\\s*@\\w+.*");
    // where a block tag starts, and its name and what follows it
    private static final Pattern NEXT_TAG = Pattern.compile("\\n\\s*(?=@\\w)");
    private static final Pattern TAG = Pattern.compile("(?s)^@(\\w+)\\s*(.*)");
    private static final Pattern PARAMETER = Pattern.compile("(?s)^(\\S+)\\s*(.*)");
    private static final Pattern INLINE_TAG = Pattern.compile("\\{@(\\w+)\\s+([^}]*)}");
    // what stands for the brackets of code while the tags of HTML are taken out: List<String> is no tag
    private static final char OPEN = '\u0001';
    private static final char CLOSE = '\u0002';
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern TYPE_ARGUMENTS = Pattern.compile("<[^<>]*>");
    private static final Pattern TYPE_ANNOTATION = Pattern.compile("@[\\w.]+(\\([^)]*\\))?\\s*");
    private static final int MAX_LENGTH = 400;
    // a documented function that is declared several times over: an annotation, which is applied in more than one form.
    // The comment is on one line, or on lines of their own.
    // the name the declarations share is matched once, in the first, and referred to in those that follow
    @SuppressWarnings("RegExpSuspiciousBackref")
    private static final Pattern DOCUMENTED_FUNCTION = Pattern.compile(
        "(?m)^( *)(/\\*\\* .* \\*/|/\\*\\*\\n(?:\\1 \\*.*\\n)*?\\1 \\*/)\\n(\\1export function (\\w+)\\b.*\\n)((?:\\1export function \\4\\b.*\\n)+)");

    private JavadocReader() {
    }

    /**
     * @param sourceRoots The directories Java packages start in, and jars of sources
     * @param packages Selects the packages to read
     * @return For each documented type, by its name with nested types separated by dots, the description of the
     *     type under the empty key. A documented method is kept under three keys: its parameter types, see
     *     {@link #signatureKey}, its number of parameters, see {@link #arityKey}, and its name. Of overloads, the first
     *     keeps a key they share. The declarations look an overload up by those keys in that order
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
        if (compiler == null) {
            // a Java runtime without the compiler, which parses the sources: the declarations are written without
            // documentation
            return documentation;
        }
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
            Iterable<? extends JavaFileObject> units = files.getJavaFileObjectsFromPaths(sources);
            JavacTask task = (JavacTask) compiler.getTask(null, files, diagnostic -> { }, List.of("-proc:none"), null, units);
            DocTrees docTrees = DocTrees.instance(task);
            for (CompilationUnitTree unit : task.parse()) {
                String packageName = unit.getPackageName() == null ? "" : unit.getPackageName().toString();
                new TreePathScanner<@Nullable Void, @Nullable Void>() {
                    private final Deque<String> types = new ArrayDeque<>();

                    @Override
                    public @Nullable Void visitClass(ClassTree node, @Nullable Void unused) {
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
                    public @Nullable Void visitMethod(MethodTree node, @Nullable Void unused) {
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

                    private void remember(String member, @Nullable String comment) {
                        String text = comment == null ? "" : describe(comment);
                        if (!text.isEmpty() && !types.isEmpty()) {
                            String type = String.join(".", types);
                            documentation.computeIfAbsent(packageName.isEmpty() ? type : packageName + "." + type, ignored -> new HashMap<>()).putIfAbsent(member, text);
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
            StringBuilder each = new StringBuilder(comment).append(documented.group(3));
            for (String line : documented.group(5).split("\n")) {
                each.append(comment).append(line).append('\n');
            }
            documented.appendReplacement(all, Matcher.quoteReplacement(each.toString()));
        }
        return documented.appendTail(all).toString();
    }

    /**
     * Writes documentation as a comment of TypeScript: on one line, or with a tag on each of the lines after its
     * description, where a tag is read only at the start of a line.
     *
     * @param body Where it is written
     * @param indent What each line starts with
     * @param documentation The documentation, as {@link #describe} gives it, or null for none
     */
    static void comment(StringBuilder body, String indent, @Nullable String documentation) {
        if (documentation == null || documentation.isBlank()) {
            return;
        }
        if (documentation.indexOf('\n') < 0) {
            body.append(indent).append("/** ").append(documentation.replace("*/", "* /")).append(" */\n");
            return;
        }
        body.append(indent).append("/**\n");
        documentation.lines().forEach(each -> body.append(indent).append(" * ").append(each.replace("*/", "* /")).append('\n'));
        body.append(indent).append(" */\n");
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

    /**
     * @param comment A documentation comment of Java, without its stars
     * @return Its description, on the first line, and on a line of its own each of the tags an editor shows, as
     *     TypeScript writes them: {@code @param}, {@code @returns} and {@code @deprecated}
     */
    static String describe(String comment) {
        Matcher tags = BLOCK_TAGS.matcher(comment);
        boolean tagged = tags.find();
        List<String> lines = new ArrayList<>();
        String description = plain(tagged ? comment.substring(0, tags.start()) : comment);
        if (!description.isEmpty()) {
            lines.add(description);
        }
        for (String block : tagged ? NEXT_TAG.split(comment.substring(tags.start()).strip()) : new String[0]) {
            Matcher tag = TAG.matcher(block.strip());
            if (!tag.find()) {
                continue;
            }
            String text = tag.group(2);
            switch (tag.group(1)) {
                case "param" -> {
                    Matcher parameter = PARAMETER.matcher(text);
                    // a type parameter, <T>, is none of a function
                    if (parameter.find() && !parameter.group(1).startsWith("<")) {
                        lines.add(("@param " + parameter.group(1) + " " + plain(parameter.group(2))).strip());
                    }
                }
                case "return" -> lines.add(("@returns " + plain(text)).strip());
                case "deprecated" -> lines.add(("@deprecated " + plain(text)).strip());
                default -> {
                    // what an editor does not show of a declaration of Java
                }
            }
        }
        return String.join("\n", lines);
    }

    // A text of a comment as a line of words: the text of each inline tag, without HTML, the code as it is written
    private static String plain(String comment) {
        Matcher inline = INLINE_TAG.matcher(comment);
        StringBuilder replaced = new StringBuilder();
        while (inline.find()) {
            String text = inline.group(2);
            if (inline.group(1).equals("code") || inline.group(1).equals("literal")) {
                text = text.replace('<', OPEN).replace('>', CLOSE);
            }
            inline.appendReplacement(replaced, Matcher.quoteReplacement(text));
        }
        String text = inline.appendTail(replaced).toString();
        text = HTML_TAG.matcher(text).replaceAll(" ");
        text = text.replace(OPEN, '<').replace(CLOSE, '>').replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
        text = WHITESPACE.matcher(text).replaceAll(" ").strip();
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH).strip() + "…" : text;
    }
}
