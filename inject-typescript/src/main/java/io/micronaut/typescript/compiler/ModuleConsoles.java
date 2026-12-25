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
import io.micronaut.typescript.compiler.SourceWraps.Wrap;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Gives a module of the application a console of its own, whose logger is named after the module: what
 * {@code shop/orders.ts} writes to its console is logged by {@code shop.orders}, so that a level is set for a part of
 * an application, as it is for a package of Java.
 *
 * <p>A module that names {@code console} is written to import it, before everything else it imports:</p>
 * <pre>{@code
 * import console from "micronaut-console:shop.orders";
 * }</pre>
 * <p>The run time answers the import with the console of that logger. An import is there before the first statement
 * of any module that imports this one runs, also where two modules import each other, which a constant of the
 * module would not be. A module that declares something of the name {@code console} keeps what it declares, and a
 * test file keeps the console of the global object: a test replaces a method of that one to see what was logged, and
 * the console of a module calls whatever is there.</p>
 *
 * <p>The change is made to the copy of the sources the JavaScript is emitted from, where the first statement starts
 * and on its line, so every line stays the line it was.</p>
 */
@Internal
final class ModuleConsoles {

    /** What an import of the console of a logger starts with, before the name of the logger. */
    static final String SCHEME = "micronaut-console:";

    private static final String CONSOLE = "console";
    // what an identifier is the name of, where it declares a value
    private static final Set<String> DECLARATIONS = Set.of("VariableDeclaration", "Parameter", "BindingElement", "FunctionDeclaration", "FunctionExpression",
        "ClassDeclaration", "ClassExpression", "ImportClause", "ImportSpecifier", "NamespaceImport", "ImportEqualsDeclaration", "EnumDeclaration",
        "ModuleDeclaration");
    // what an identifier is the name of, where it names a property or a member and not the variable
    private static final Set<String> MEMBERS = Set.of("PropertyAccessExpression", "PropertyAssignment", "PropertyDeclaration", "PropertySignature",
        "MethodDeclaration", "MethodSignature", "GetAccessor", "SetAccessor", "EnumMember", "JsxAttribute");
    private static final String TEST_PACKAGE = "vitest";
    // before everything else that is put where the source starts
    private static final int RANK = -2;

    private ModuleConsoles() {
    }

    /**
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @param sourceRoot The directory of the sources, which the name of a logger leaves out
     * @return The import that is put where each file starts, by the file, for the files that are given one
     */
    static Map<String, List<Wrap>> imports(List<TscSourceFile> parsed, Set<String> files, String sourceRoot) {
        Map<String, List<Wrap>> all = new LinkedHashMap<>();
        for (TscSourceFile file : parsed) {
            if (files.contains(file.fileName())) {
                String logger = logger(file.fileName(), sourceRoot);
                if (logger != null && namesConsole(file)) {
                    int at = importPlace(file);
                    all.put(file.fileName(), List.of(new Wrap(at, at, "import " + CONSOLE + " from \"" + SCHEME + logger + "\";", "", RANK)));
                }
            }
        }
        return all;
    }

    /**
     * @param fileName The path of a source
     * @param sourceRoot The directory of the sources
     * @return The name of the logger of the module: its path under the directory of the sources, without what the
     *     name of the file ends with, and with a dot for each slash. Null for a file that is no module of the
     *     application or is a test file.
     */
    static @Nullable String logger(String fileName, String sourceRoot) {
        String name = fileName.replace('\\', '/');
        String root = sourceRoot.replace('\\', '/');
        // a directory beside it whose name starts with that of the source directory is no part of it
        root = root.endsWith("/") ? root : root + "/";
        if (!name.toLowerCase(Locale.ROOT).startsWith(root.toLowerCase(Locale.ROOT)) || name.endsWith(".d.ts")) {
            return null;
        }
        String relative = name.substring(root.length());
        while (relative.startsWith("/")) {
            relative = relative.substring(1);
        }
        int extension = relative.lastIndexOf('.');
        if (extension <= relative.lastIndexOf('/') + 1) {
            return null;
        }
        relative = relative.substring(0, extension);
        if (relative.endsWith(".test") || relative.endsWith(".spec")) {
            return null;
        }
        StringBuilder logger = new StringBuilder(relative.length());
        for (int i = 0; i < relative.length(); i++) {
            char c = relative.charAt(i);
            // what a name of a logger and the address of a module both take
            logger.append(c == '/' ? '.' : Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-' || c == '$' ? c : '_');
        }
        return logger.toString();
    }

    // Where the import is put: where the first statement starts, after the mark of the order of the bytes and the
    // comments of the compiler before it, /// <reference types="node" />, which are read only before any statement.
    // The first statement is on its line as before.
    private static int importPlace(TscSourceFile file) {
        List<Integer> statements = file.list(file.root(), "statements");
        String text = file.text();
        int start = text.startsWith("\uFEFF") ? 1 : 0;
        return statements.isEmpty() ? start : Math.max(start, JavaAnnotationDecorators.tokenStart(text, file.pos(statements.get(0)), file.end(statements.get(0))));
    }

    // Whether an identifier is the name of a property or a member, as in obj.console and { console: 1 }, which is no
    // use of the variable
    private static boolean isMemberName(TscSourceFile file, int node, int parent) {
        if (parent == 0 || file.child(parent, "name") != node) {
            return false;
        }
        return MEMBERS.contains(file.kindName(parent));
    }

    // Whether a file names the console of the global object: it uses the name, declares nothing of the name, and
    // is no test file, which imports from Vitest
    private static boolean namesConsole(TscSourceFile file) {
        if (file.text().startsWith("#!")) {
            return false;
        }
        boolean named = false;
        for (int node = 1; node < file.nodeCount(); node++) {
            if (file.is(node, "Identifier") && CONSOLE.equals(file.text(node))) {
                int parent = file.parent(node);
                if (parent != 0 && DECLARATIONS.contains(file.kindName(parent)) && file.child(parent, "name") == node) {
                    return false;
                }
                named = named || !isMemberName(file, node, parent) && !(file.is(parent, "QualifiedName") && file.child(parent, "right") == node);
            }
        }
        if (!named) {
            return false;
        }
        for (int statement : file.list(file.root(), "statements")) {
            if (file.is(statement, "ImportDeclaration")) {
                String specifier = file.text(file.child(statement, "moduleSpecifier"));
                if (specifier != null && (specifier.equals(TEST_PACKAGE) || specifier.startsWith(TEST_PACKAGE + "/"))) {
                    return false;
                }
            }
        }
        return true;
    }
}
