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
package io.micronaut.typescript.compiler;

import io.micronaut.core.annotation.Internal;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Takes the decorators that apply a Java annotation out of the copy of the sources the JavaScript is emitted from. Such
 * a decorator does nothing when its module loads, since the build read it from the source, but what it is given is
 * evaluated there. A class it names then has to exist by that time, which it does not where the module of that class
 * imports the module of the decorated one: {@code @DefaultImplementation(DefaultResponseStrategy)} on the class that
 * {@code DefaultResponseStrategy} extends. Without the decorator the module no longer needs the import, and the
 * compiler leaves it out of the JavaScript.
 *
 * <p>Each decorator is overwritten with spaces, so that every line and column stays the one it was. A decorator
 * applies a Java annotation when the name it starts with is imported from a {@code java:} module.</p>
 */
@Internal
final class JavaAnnotationDecorators {

    private static final String JAVA_SCHEME = "java:";

    private JavaAnnotationDecorators() {
    }

    /**
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @return The text of every one of those files that has such a decorator, without them, by the file
     */
    static Map<String, String> removed(List<TscSourceFile> parsed, Set<String> files) {
        Map<String, String> removed = new LinkedHashMap<>();
        for (TscSourceFile file : parsed) {
            if (!files.contains(file.fileName())) {
                continue;
            }
            String text = file.text();
            char[] changed = null;
            for (int[] decorator : decorators(file, javaNames(file))) {
                if (changed == null) {
                    changed = text.toCharArray();
                }
                for (int i = decorator[0]; i < decorator[1]; i++) {
                    if (changed[i] != '\n' && changed[i] != '\r') {
                        changed[i] = ' ';
                    }
                }
            }
            if (changed != null) {
                removed.put(file.fileName(), new String(changed));
            }
        }
        return removed;
    }

    /**
     * @param file A source as the compiler parsed it
     * @param offset A place in its text
     * @return Whether a decorator that applies a Java annotation holds that place
     */
    static boolean holds(TscSourceFile file, int offset) {
        for (int[] decorator : decorators(file, javaNames(file))) {
            if (offset >= decorator[0] && offset < decorator[1]) {
                return true;
            }
        }
        return false;
    }

    // where each decorator that applies a Java annotation starts and ends in the text, from its @
    private static List<int[]> decorators(TscSourceFile file, Set<String> javaNames) {
        List<int[]> decorators = new ArrayList<>();
        if (javaNames.isEmpty()) {
            return decorators;
        }
        String text = file.text();
        for (int node = 1; node < file.nodeCount(); node++) {
            if (file.is(node, "Decorator") && javaNames.contains(rootName(file, file.child(node, "expression")))) {
                int start = tokenStart(text, file.pos(node), file.end(node));
                if (start < file.end(node) && text.charAt(start) == '@') {
                    decorators.add(new int[] {start, file.end(node)});
                }
            }
        }
        return decorators;
    }

    // where the first token after the comments and white space from pos starts: the position of a node includes what
    // precedes it, a documentation comment that may hold an @ of its own, {@link X}
    static int tokenStart(String text, int pos, int end) {
        int i = pos;
        while (i < end) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (text.startsWith("//", i)) {
                int eol = text.indexOf('\n', i);
                i = eol < 0 ? end : eol + 1;
            } else if (text.startsWith("/*", i)) {
                int close = text.indexOf("*/", i + 2);
                i = close < 0 ? end : close + 2;
            } else {
                return i;
            }
        }
        return end;
    }

    // the names that a file imports from java: modules, a namespace among them
    private static Set<String> javaNames(TscSourceFile file) {
        Set<String> names = new HashSet<>();
        for (int statement : file.list(file.root(), "statements")) {
            if (!file.is(statement, "ImportDeclaration")) {
                continue;
            }
            String specifier = file.text(file.child(statement, "moduleSpecifier"));
            int clause = file.child(statement, "importClause");
            if (specifier == null || !specifier.startsWith(JAVA_SCHEME) || clause == 0) {
                continue;
            }
            int bindings = file.child(clause, "namedBindings");
            if (bindings == 0) {
                continue;
            }
            if (file.is(bindings, "NamespaceImport")) {
                addName(names, file.text(file.child(bindings, "name")));
                continue;
            }
            for (int element : file.list(bindings, "elements")) {
                addName(names, file.text(file.child(element, "name")));
            }
        }
        return names;
    }

    private static void addName(Set<String> names, @Nullable String name) {
        if (name != null) {
            names.add(name);
        }
    }

    // the name an expression such as Introspected.Property({ ... }) starts with
    private static @Nullable String rootName(TscSourceFile file, int expression) {
        int node = expression;
        while (node != 0 && !file.is(node, "Identifier")) {
            if (file.is(node, "CallExpression") || file.is(node, "PropertyAccessExpression") || file.is(node, "ParenthesizedExpression")) {
                node = file.child(node, "expression");
            } else {
                return "";
            }
        }
        return node == 0 ? "" : file.text(node);
    }
}
