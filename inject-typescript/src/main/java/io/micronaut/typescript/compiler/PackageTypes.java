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
import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscResponse;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes out the types that a source takes from an npm package. A library of schemas, as Zod is, has the compiler
 * work a type out of a value: {@code z.infer<typeof Draft>} is the type of what the schema {@code Draft} accepts.
 * Such a type is declared by the package with types of its own, which mean nothing to Java, and only the checker
 * knows what it comes to. So the checker is asked, and what it prints is written into the copy of the sources the
 * model is read from, in place of the name: an object type, which is data like any other written in place.
 *
 * <p>A parameter that a schema checks, {@code @Checked(Draft)}, is given what the schema takes in the same way: the
 * type argument of the decorator, which the source leaves to the compiler, is written into the copy.</p>
 *
 * <p>Only a name that the file imports from a package is asked for, so a source that imports none costs nothing.
 * What the checker prints as the source wrote it is left alone, as the name of a class of a package is.</p>
 */
@Internal
final class PackageTypes {

    /** The decorator of the helper module that has a schema check a parameter. */
    static final String CHECKED = "Checked";
    private static final String EXPRESSION = "expression";
    private static final String HELPER_MODULE = "micronaut";
    private static final Set<String> SCHEMES = Set.of("java:", "node:");
    // a function or a block, in which a type is of no signature
    private static final Set<String> BODIES = Set.of("Block", "ArrowFunction", "FunctionExpression");
    // TypeFormatFlags.NoTruncation: a type is printed in full, however long
    private static final int NO_TRUNCATION = 1;
    private static final String CHECKED_TYPE = "CheckedParameter<";
    private static final String HELPER_IMPORT = "import(\"" + HELPER_MODULE + "\").";
    // the types that take another as it is written, of which a union would be read as something else
    private static final Set<String> OPERATORS = Set.of("ArrayType", "IndexedAccessType", "TypeOperator", "IntersectionType", "OptionalType", "RestType");

    private PackageTypes() {
    }

    /**
     * @param client The compiler
     * @param session The snapshot and the project the sources were checked in
     * @param parsed The sources
     * @param files The files whose model is read
     * @return For each source that names such a type, what to write in its copy and where
     */
    static Map<TscSourceFile, List<InferredTypes.Edit>> write(TscApiClient client, Map<String, Object> session, List<TscSourceFile> parsed, Set<String> files) {
        List<Named> named = new ArrayList<>();
        for (TscSourceFile file : parsed) {
            if (!files.contains(file.fileName())) {
                continue;
            }
            Set<String> packages = new HashSet<>();
            Set<String> checks = new HashSet<>();
            imported(file, packages, checks);
            if (packages.isEmpty() && checks.isEmpty()) {
                continue;
            }
            for (int statement : file.list(file.root(), "statements")) {
                collect(file, statement, packages, checks, named);
            }
        }
        if (named.isEmpty()) {
            return Map.of();
        }
        List<String> handles = new ArrayList<>();
        for (Named name : named) {
            handles.add(name.file().handle(name.node()));
        }
        Map<String, Object> params = new LinkedHashMap<>(session);
        params.put("locations", handles);
        JsonNode types = client.request("getTypeAtLocations", params);
        List<Integer> asked = new ArrayList<>();
        List<TscApiClient.Request> requests = new ArrayList<>();
        for (int i = 0; i < named.size(); i++) {
            JsonNode type = TscResponse.element(types, i);
            JsonNode id = type == null || !type.isObject() ? null : TscResponse.optional(type, "id");
            if (id != null && id.isNumber()) {
                Map<String, Object> request = new LinkedHashMap<>(session);
                request.put("type", id.getLongValue());
                request.put("flags", NO_TRUNCATION);
                request.put("location", handles.get(i));
                asked.add(i);
                requests.add(new TscApiClient.Request("typeToString", request));
            }
        }
        List<JsonNode> texts = client.batch(requests);
        Map<TscSourceFile, List<InferredTypes.Edit>> edits = new LinkedHashMap<>();
        for (int i = 0; i < asked.size(); i++) {
            Named name = named.get(asked.get(i));
            JsonNode text = texts.get(i);
            InferredTypes.Edit edit = text.isString() ? name.edit(text.getStringValue()) : null;
            if (edit != null) {
                edits.computeIfAbsent(name.file(), ignored -> new ArrayList<>()).add(edit);
            }
        }
        return edits;
    }

    // The names a file imports from a package of npm, and those it has for the decorator that checks a parameter
    private static void imported(TscSourceFile file, Set<String> packages, Set<String> checks) {
        for (int statement : file.list(file.root(), "statements")) {
            if (!file.is(statement, "ImportDeclaration")) {
                continue;
            }
            String specifier = file.text(file.child(statement, "moduleSpecifier"));
            int clause = file.child(statement, "importClause");
            if (specifier == null || clause == 0) {
                continue;
            }
            boolean helper = specifier.equals(HELPER_MODULE);
            if (!helper && !isPackage(specifier)) {
                continue;
            }
            int bindings = file.child(clause, "namedBindings");
            if (helper) {
                for (int element : bindings != 0 && file.is(bindings, "NamedImports") ? file.list(bindings, "elements") : List.<Integer>of()) {
                    int property = file.child(element, "propertyName");
                    String local = file.text(file.child(element, "name"));
                    if (local != null && CHECKED.equals(property == 0 ? local : file.text(property))) {
                        checks.add(local);
                    }
                }
                continue;
            }
            add(packages, file.text(file.child(clause, "name")));
            if (bindings != 0 && file.is(bindings, "NamespaceImport")) {
                add(packages, file.text(file.child(bindings, "name")));
            } else if (bindings != 0) {
                for (int element : file.list(bindings, "elements")) {
                    add(packages, file.text(file.child(element, "name")));
                }
            }
        }
    }

    private static void add(Set<String> names, @Nullable String name) {
        if (name != null && !name.isEmpty()) {
            names.add(name);
        }
    }

    // A package is imported by its name: no path, no module of Java or of the run time
    private static boolean isPackage(String specifier) {
        if (specifier.isEmpty() || specifier.charAt(0) == '.' || specifier.charAt(0) == '/' || specifier.startsWith(HELPER_MODULE + "/")) {
            return false;
        }
        return SCHEMES.stream().noneMatch(specifier::startsWith);
    }

    private static void collect(TscSourceFile file, int node, Set<String> packages, Set<String> checks, List<Named> named) {
        String kind = file.kindName(node);
        if (BODIES.contains(kind)) {
            return;
        }
        if (kind.equals("TypeReference") && packages.contains(rootName(file, file.child(node, "typeName")))) {
            // what it is given need not be asked for: the answer has it
            named.add(new Named(file, node, false));
            return;
        }
        if (kind.equals("Decorator")) {
            int call = file.child(node, EXPRESSION);
            if (file.is(call, "CallExpression") && file.is(owner(file, node), "Parameter")
                && checks.contains(file.text(file.child(call, EXPRESSION))) && file.list(call, "typeArguments").isEmpty()) {
                named.add(new Named(file, call, true));
            }
            return;
        }
        for (int child : file.children(node)) {
            collect(file, child, packages, checks, named);
        }
    }

    // What a node is written in: a list it is an element of is a node of its own
    private static int owner(TscSourceFile file, int node) {
        int parent = file.parent(node);
        while (parent != 0 && file.kind(parent) == TscSourceFile.NODE_LIST) {
            parent = file.parent(parent);
        }
        return parent;
    }

    private static @Nullable String rootName(TscSourceFile file, int name) {
        int current = name;
        while (current != 0 && file.is(current, "QualifiedName")) {
            current = file.child(current, "left");
        }
        return current != 0 && file.is(current, "Identifier") ? file.text(current) : null;
    }

    /**
     * A place the checker is asked about.
     *
     * @param file The source
     * @param node The name of a type of a package, or the call of the decorator that checks a parameter
     * @param check Whether it is the call
     */
    private record Named(TscSourceFile file, int node, boolean check) {

        // What is written for what the checker printed, or null where nothing is
        InferredTypes.@Nullable Edit edit(String printed) {
            String text = file.text();
            if (check) {
                // the decorator is declared to answer with what the schema takes: CheckedParameter<{ name: string }>
                // named by the module, since the source need not import the type
                String type = printed.strip();
                if (type.startsWith(HELPER_IMPORT)) {
                    type = type.substring(HELPER_IMPORT.length());
                }
                if (!type.startsWith(CHECKED_TYPE) || !type.endsWith(">")) {
                    return null;
                }
                String input = type.substring(CHECKED_TYPE.length(), type.length() - 1).strip();
                int callee = file.end(file.child(node, EXPRESSION));
                return input.isEmpty() || input.equals("unknown") || input.equals("any") ? null : new InferredTypes.Edit(callee, callee, "<" + oneLine(input) + ">");
            }
            int start = JavaAnnotationDecorators.tokenStart(text, file.pos(node), file.end(node));
            String written = text.substring(start, file.end(node));
            String type = oneLine(printed.strip());
            if (type.isEmpty() || type.equals(oneLine(written)) || type.equals("any") || type.equals("unknown") || type.equals("never")) {
                return null;
            }
            // each line stays the line it was: what follows the first line of the name goes with it
            boolean operand = OPERATORS.contains(file.kindName(owner(file, node)));
            StringBuilder replaced = new StringBuilder(operand ? "(" + type + ")" : type);
            for (int i = start; i < file.end(node); i++) {
                if (text.charAt(i) == '\n') {
                    replaced.append('\n');
                }
            }
            return new InferredTypes.Edit(start, file.end(node), replaced.toString());
        }

        private static String oneLine(String type) {
            return type.replaceAll("\\s*[\\r\\n]+\\s*", " ");
        }
    }
}
