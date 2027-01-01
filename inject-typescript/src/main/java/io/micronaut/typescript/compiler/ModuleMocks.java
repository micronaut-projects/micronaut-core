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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Has a test file that calls {@code vi.mock} import what it imports after those calls.
 *
 * <p>Vitest replaces a module for a test file: {@code vi.mock("./rates", factory)} says so, and the modules the file
 * imports are then given what the factory returns in the place of the module. An import of a module is done before
 * the first statement of the module runs, so on Node Vitest rewrites the file, through Vite, to call {@code vi.mock}
 * first. Nothing rewrites a module here but this build, which does the same from the other end: in a test file that
 * has such a call among its statements, an import becomes one that waits, after the last of those calls:</p>
 * <pre>{@code
 * import { quote } from "./quotes";            // becomes spaces, and after the last vi.mock(...) of the file:
 * ; await globalThis.__vitest_mocker__?.resolveMocks(); const __micronautM0 = await import("./quotes"); const { quote } = __micronautM0;
 * }</pre>
 * <p>What is imported from Vitest, from the run time and from Java stays where it is: the calls need {@code vi}, and
 * none of them is a module a test replaces. An import of types alone is none the compiler emits. The change is made
 * to the copy of the sources the JavaScript is emitted from and adds no line, so every line stays the line it was.</p>
 *
 * <p>A statement between the imports and the calls that uses what an import names runs before the import does, and
 * fails. A call of {@code vi.mock} inside a function is no statement of the file, and replaces nothing.</p>
 */
@Internal
final class ModuleMocks {

    private static final String EXPRESSION = "expression";

    private static final String VI = "vi";
    private static final Set<String> CALLS = Set.of("mock", "unmock");
    private static final List<String> TEST_FILES = List.of(".test.ts", ".spec.ts", ".test.mts", ".spec.mts");
    // what a test file imports that is no module a test replaces
    private static final Set<String> KEPT = Set.of("vitest", "micronaut", "micronaut/test");
    private static final List<String> KEPT_PREFIXES = List.of("vitest/", "java:", "micronaut-");
    private static final String RESOLVE = "; await globalThis.__vitest_mocker__?.resolveMocks();";
    private static final String MODULE = "__micronautM";
    // after what closes around the same place
    private static final int RANK = 5;

    private ModuleMocks() {
    }

    /**
     * @param parsed The sources as the compiler parsed them
     * @param files The files to emit JavaScript for
     * @return What is changed of each test file that calls {@code vi.mock}, by the file
     */
    static Map<String, Deferral> deferrals(List<TscSourceFile> parsed, Set<String> files) {
        Map<String, Deferral> all = new LinkedHashMap<>();
        for (TscSourceFile file : parsed) {
            if (files.contains(file.fileName()) && TEST_FILES.stream().anyMatch(file.fileName()::endsWith) && file.text().contains("vi.")) {
                Deferral deferral = deferral(file);
                if (deferral != null) {
                    all.put(file.fileName(), deferral);
                }
            }
        }
        return all;
    }

    private static @Nullable Deferral deferral(TscSourceFile file) {
        List<Integer> statements = file.list(file.root(), "statements");
        int last = -1;
        for (int statement : statements) {
            if (isMock(file, statement)) {
                last = Math.max(last, file.end(statement));
            }
        }
        if (last < 0) {
            return null;
        }
        List<int[]> blanked = new ArrayList<>();
        List<Wrap> wraps = new ArrayList<>();
        StringBuilder afterLast = new StringBuilder(RESOLVE);
        int count = 0;
        for (int statement : statements) {
            if (!file.is(statement, "ImportDeclaration")) {
                continue;
            }
            int specifier = file.child(statement, "moduleSpecifier");
            String imported = specifier == 0 ? null : file.text(specifier);
            if (imported == null || KEPT.contains(imported) || KEPT_PREFIXES.stream().anyMatch(imported::startsWith)) {
                continue;
            }
            String waiting = waiting(file, statement, tokenText(file, specifier), count);
            if (waiting == null) {
                continue;
            }
            count++;
            int start = JavaAnnotationDecorators.tokenStart(file.text(), file.pos(statement), file.end(statement));
            blanked.add(new int[] {start, file.end(statement)});
            if (start < last) {
                afterLast.append(' ').append(waiting);
            } else {
                // an import after the calls waits where it stands
                wraps.add(new Wrap(file.end(statement), file.end(statement), "", " " + waiting, RANK));
            }
        }
        wraps.add(new Wrap(last, last, "", afterLast.toString(), RANK));
        return new Deferral(blanked, wraps);
    }

    // Whether a statement of a file is a call of vi.mock or vi.unmock
    private static boolean isMock(TscSourceFile file, int statement) {
        if (!file.is(statement, "ExpressionStatement")) {
            return false;
        }
        int call = file.child(statement, EXPRESSION);
        if (call == 0 || !file.is(call, "CallExpression")) {
            return false;
        }
        int callee = file.child(call, EXPRESSION);
        if (callee == 0 || !file.is(callee, "PropertyAccessExpression")) {
            return false;
        }
        // by the names, and not by the text, which has the comment before the statement in it
        String name = file.text(file.child(callee, "name"));
        return VI.equals(file.text(file.child(callee, EXPRESSION))) && name != null && CALLS.contains(name);
    }

    // The import of a statement as one that waits: null for an import of types alone, which the compiler emits nothing for
    private static @Nullable String waiting(TscSourceFile file, int statement, String specifier, int index) {
        int clause = file.child(statement, "importClause");
        if (clause == 0) {
            // for what the module does as it is loaded
            return "await import(" + specifier + ");";
        }
        if (isTypeOnly(file, clause)) {
            return null;
        }
        String module = MODULE + index;
        StringBuilder names = new StringBuilder();
        String whole = file.text(file.child(clause, "name"));
        if (whole != null && !whole.isEmpty()) {
            names.append(" const ").append(whole).append(" = ").append(module).append(".default;");
        }
        int bindings = file.child(clause, "namedBindings");
        String namespace = bindings != 0 && file.is(bindings, "NamespaceImport") ? file.text(file.child(bindings, "name")) : null;
        if (namespace != null) {
            names.append(" const ").append(namespace).append(" = ").append(module).append(';');
        } else if (bindings != 0 && !file.is(bindings, "NamespaceImport")) {
            List<String> named = new ArrayList<>();
            for (int element : file.list(bindings, "elements")) {
                if (isTypeOnly(file, element)) {
                    continue;
                }
                int property = file.child(element, "propertyName");
                String local = file.text(file.child(element, "name"));
                if (local == null) {
                    continue;
                }
                named.add(property == 0 ? local : tokenText(file, property) + ": " + local);
            }
            if (!named.isEmpty()) {
                names.append(" const { ").append(String.join(", ", named)).append(" } = ").append(module).append(';');
            }
        }
        if (names.isEmpty()) {
            return null;
        }
        return "const " + module + " = await import(" + specifier + ");" + names;
    }

    // The text of a node from its first token: without the comments before it, which would end a line where the text
    // is put on one, and without white space
    private static String tokenText(TscSourceFile file, int node) {
        String text = file.text();
        return text.substring(JavaAnnotationDecorators.tokenStart(text, file.pos(node), file.end(node)), file.end(node)).strip();
    }

    /**
     * @param file A source as the compiler parsed it
     * @param node An import clause or an import specifier
     * @return Whether it imports types alone: it starts with the keyword type, which is no name it imports, as it is
     *     in {@code import type from}, {@code import type, { a } from} and {@code import { type as other }}
     */
    static boolean isTypeOnly(TscSourceFile file, int node) {
        String text = tokenText(file, node);
        if (!text.startsWith("type") || text.length() == "type".length() || Character.isJavaIdentifierPart(text.charAt("type".length()))) {
            return false;
        }
        String rest = text.substring(JavaAnnotationDecorators.tokenStart(text, "type".length(), text.length()));
        if (rest.isEmpty() || rest.startsWith(",")) {
            return false;
        }
        if (isWord(rest, "as")) {
            // type as other renames what is named type, and type as as other imports the type named as
            String renamed = rest.substring(JavaAnnotationDecorators.tokenStart(rest, 2, rest.length()));
            return renamed.isEmpty() || isWord(renamed, "as");
        }
        return true;
    }

    private static boolean isWord(String text, String word) {
        return text.startsWith(word) && (text.length() == word.length() || !Character.isJavaIdentifierPart(text.charAt(word.length())));
    }

    /**
     * What is changed of a test file.
     *
     * @param blanked The imports that are taken out, each by where it starts and ends
     * @param wraps What is put in: the imports that wait
     */
    record Deferral(List<int[]> blanked, List<Wrap> wraps) {

        /**
         * @param text The text of the source, or of a copy of it that is as long
         * @return The text with spaces in the place of each import that is taken out, so that every offset stays
         */
        String blank(String text) {
            StringBuilder blank = new StringBuilder(text);
            for (int[] range : blanked) {
                for (int i = range[0]; i < range[1] && i < blank.length(); i++) {
                    char c = blank.charAt(i);
                    if (c != '\n' && c != '\r') {
                        blank.setCharAt(i, ' ');
                    }
                }
            }
            return blank.toString();
        }
    }
}
