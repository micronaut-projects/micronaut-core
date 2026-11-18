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
            Set<String> javaNames = javaNames(file);
            if (javaNames.isEmpty()) {
                continue;
            }
            String text = file.text();
            char[] changed = null;
            for (int node = 1; node < file.nodeCount(); node++) {
                if (!file.is(node, "Decorator") || !javaNames.contains(rootName(file, file.child(node, "expression")))) {
                    continue;
                }
                if (changed == null) {
                    changed = text.toCharArray();
                }
                int start = text.indexOf('@', file.pos(node));
                for (int i = start; i >= 0 && i < file.end(node); i++) {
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
                names.add(file.text(file.child(bindings, "name")));
                continue;
            }
            for (int element : file.list(bindings, "elements")) {
                names.add(file.text(file.child(element, "name")));
            }
        }
        names.remove(null);
        return names;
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
