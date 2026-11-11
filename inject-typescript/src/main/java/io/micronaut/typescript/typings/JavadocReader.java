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
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import io.micronaut.core.annotation.Experimental;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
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
    private static final int MAX_LENGTH = 400;

    private JavadocReader() {
    }

    /**
     * @param sourceRoots The directories Java packages start in
     * @param packages Selects the packages to read
     * @return For each documented type, by its name with nested types separated by dots, the description of the
     *     type under the empty key and of each documented method under the method's name
     * @throws IOException If a source cannot be read
     */
    public static Map<String, Map<String, String>> read(List<Path> sourceRoots, Predicate<String> packages) throws IOException {
        List<Path> sources = new ArrayList<>();
        for (Path root : sourceRoots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(file -> file.toString().endsWith(".java"))
                    .filter(file -> packages.test(root.relativize(file.getParent()).toString().replace(file.getFileSystem().getSeparator(), ".")))
                    .forEach(sources::add);
            }
        }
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
                        remember(node.getName().toString(), docTrees.getDocComment(getCurrentPath()));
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

    private static String describe(String comment) {
        String text = BLOCK_TAGS.matcher(comment).replaceFirst("");
        text = INLINE_TAG.matcher(text).replaceAll("$1");
        text = HTML_TAG.matcher(text).replaceAll(" ");
        text = WHITESPACE.matcher(text).replaceAll(" ").strip();
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH).strip() + "…" : text;
    }
}
