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
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Collects identifier locations across TypeScript source files and resolves their symbols and
 * literal types in bulk through {@link TscApiClient}.
 */
@Internal
final class TscSymbolResolver {

    static final long SYMBOL_CLASS = 1L << 5;
    static final long SYMBOL_TYPE_PARAMETER = 1L << 18;
    static final long SYMBOL_ALIAS = 1L << 21;
    // SymbolFlags.RegularEnum and ConstEnum
    static final long SYMBOL_ENUM = 1L << 8 | 1L << 7;
    // SymbolFlags.Function, Class and TypeAlias: what the declarations of a Java type are, and the Required type is not
    static final long SYMBOL_JAVA_TYPE = 1L << 4 | 1L << 5 | 1L << 19;
    static final String JAVA_MODULE = "\"java:";
    static final String JAVA_SCHEME = "java:";
    static final String HELPER_MODULE = "\"micronaut\".";
    static final String HELPER_MODULE_NAME = "micronaut";
    static final String ANNOTATION_FUNCTION = "annotation";
    static final String ANNOTATED_FUNCTION = "annotated";
    static final String JAVA_INTERFACE_FUNCTION = "javaInterface";

    private static final String EXPRESSION = "expression";
    private static final String ARGUMENTS = "arguments";
    private static final String IDENTIFIER = "Identifier";
    private static final String PROPERTY_ACCESS_EXPRESSION = "PropertyAccessExpression";

    private final TscApiClient client;
    private final long snapshot;
    private final String project;

    private final List<String> handles = new ArrayList<>();
    private final Map<String, Integer> lookups = new HashMap<>();
    private final Set<String> valueHandles = new HashSet<>();
    private final List<@Nullable Resolved> resolved = new ArrayList<>();
    private final Map<String, Object> literals = new HashMap<>();

    TscSymbolResolver(TscApiClient client, long snapshot, String project) {
        this.client = client;
        this.snapshot = snapshot;
        this.project = project;
    }

    /** Notes every name the checker has to resolve: the names of types, and everything inside a decorator or the declaration of an annotation. */
    void scan(TscSourceFile file) {
        scan(file, file.root(), false, memberClassNames(file));
    }

    private void scan(TscSourceFile file, int node, boolean inDecorator, Set<String> memberClasses) {
        boolean decorator = inDecorator;
        switch (file.kindName(node)) {
            case "ClassDeclaration" -> {
                // the defaults of the members of an annotation are values the checker has to resolve
                if (memberClasses.contains(String.valueOf(file.text(file.child(node, "name"))))) {
                    decorator = true;
                }
            }
            case "TypeReference" -> lookup(file, file.child(node, "typeName"), false);
            // the type of a constant, typeof Metadata, which names an annotation the sources declare
            case "TypeQuery" -> lookup(file, file.child(node, "exprName"), false);
            // a type named by the module that exports it, import("./books").Book
            case "ImportType" -> lookup(file, file.child(node, "qualifier"), false);
            case "ExpressionWithTypeArguments" -> lookup(file, file.child(node, EXPRESSION), false);
            // the class a field starts as an object of, which Java creates too where the class is data
            case "NewExpression" -> {
                int parent = file.parent(node);
                if ((file.is(parent, "PropertyDeclaration") || file.is(parent, "Parameter")) && file.list(node, ARGUMENTS).isEmpty()) {
                    lookupType(file, file.child(node, EXPRESSION));
                }
            }
            // An interface named where a Java annotation takes a class, @Replaces(Engine), is no value to the
            // checker, which resolves it where it is imported or declared
            case "ImportSpecifier", "InterfaceDeclaration" -> lookup(file, file.child(node, "name"), false);
            case "Decorator" -> decorator = true;
            case "EnumMember" -> {
                // the value of a member is what JavaScript has in its place, which the checker has worked out
                int name = file.child(node, "name");
                if (name != 0) {
                    valueHandles.add(file.handle(name));
                }
            }
            case "CallExpression" -> {
                int callee = file.child(node, EXPRESSION);
                if (file.is(callee, IDENTIFIER) && (ANNOTATION_FUNCTION.equals(file.text(callee)) || ANNOTATED_FUNCTION.equals(file.text(callee))
                    || JAVA_INTERFACE_FUNCTION.equals(file.text(callee)))) {
                    decorator = true;
                } else if (file.is(file.parent(node), "PropertyDeclaration") && file.is(callee, PROPERTY_ACCESS_EXPRESSION) && file.list(node, ARGUMENTS).isEmpty()) {
                    // the type whose static method a field starts as the result of, a builder of Java
                    lookupType(file, file.child(callee, EXPRESSION));
                }
            }
            case IDENTIFIER -> {
                if (inDecorator) {
                    int parent = file.parent(node);
                    boolean propertyName = file.is(parent, "PropertyAssignment") && file.child(parent, "name") == node;
                    if (!propertyName) {
                        // A name that is reached through another is resolved too: a constant of a class,
                        // Paths.BOOKS, has its value as a variable has, and a type that a type declares,
                        // Mapper.Mapping, is the annotation or the enum that is meant
                        lookup(file, node, true);
                    }
                }
            }
            default -> {
                // nothing to resolve
            }
        }
        for (int child : file.children(node)) {
            scan(file, child, decorator, memberClasses);
        }
    }

    /** The classes of a file that are handed to {@code annotation}, which makes their properties the members of an annotation. */
    private static Set<String> memberClassNames(TscSourceFile file) {
        Set<String> names = new HashSet<>();
        for (int statement : file.list(file.root(), "statements")) {
            if (!file.is(statement, "VariableStatement")) {
                continue;
            }
            for (int declaration : file.list(file.child(statement, "declarationList"), "declarations")) {
                int initializer = file.child(declaration, "initializer");
                if (!file.is(initializer, "CallExpression") || !ANNOTATION_FUNCTION.equals(file.text(file.child(initializer, EXPRESSION)))) {
                    continue;
                }
                List<Integer> arguments = file.list(initializer, ARGUMENTS);
                String name = arguments.size() == 1 && file.is(arguments.get(0), IDENTIFIER) ? file.text(arguments.get(0)) : null;
                if (name != null) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private void lookup(TscSourceFile file, int node, boolean value) {
        if (file.is(node, "QualifiedName")) {
            // a type named through another, as Outer.Inner: the checker resolves it at its last name
            lookup(file, file.child(node, "right"), value);
            return;
        }
        if (file.is(node, PROPERTY_ACCESS_EXPRESSION)) {
            // and a class that another declares, where a class extends it
            lookup(file, file.child(node, "name"), value);
            return;
        }
        if (!file.is(node, IDENTIFIER)) {
            return;
        }
        String handle = file.handle(node);
        if (lookups.putIfAbsent(handle, handles.size()) == null) {
            handles.add(handle);
        }
        if (value) {
            valueHandles.add(handle);
        }
    }

    // A type named in an expression, where one that another declares is the last name of it
    private void lookupType(TscSourceFile file, int node) {
        lookup(file, file.is(node, PROPERTY_ACCESS_EXPRESSION) ? file.child(node, "name") : node, false);
    }

    void resolve() {
        resolveSymbols();
        // A constant used as the value of an annotation member has a literal type, which carries its value, and so
        // has the member of an enum
        List<String> values = new ArrayList<>(valueHandles);
        if (!values.isEmpty()) {
            JsonNode types = client.request("getTypeAtLocations", params("locations", values));
            for (int i = 0; i < values.size(); i++) {
                JsonNode type = TscResponse.element(types, i);
                JsonNode value = type == null ? null : TscResponse.optional(type, "value");
                if (value != null && (value.isString() || value.isNumber() || value.isBoolean())) {
                    literals.put(values.get(i), TscResponse.value(value));
                }
            }
        }
    }

    private void resolveSymbols() {
        if (handles.isEmpty()) {
            return;
        }
        JsonNode symbols = client.request("getSymbolsAtLocations", params("locations", handles));
        List<@Nullable Object> references = new ArrayList<>();
        long[] flags = new long[handles.size()];
        List<Integer> aliases = new ArrayList<>();
        List<TscApiClient.Request> aliasRequests = new ArrayList<>();
        for (int i = 0; i < handles.size(); i++) {
            JsonNode symbol = TscResponse.element(symbols, i);
            if (symbol == null) {
                references.add(null);
                continue;
            }
            Object reference = TscResponse.value(TscResponse.member(symbol, "reference"));
            references.add(reference);
            flags[i] = TscResponse.member(symbol, "flags").getLongValue();
            if ((flags[i] & SYMBOL_ALIAS) != 0) {
                // an imported name stands for the declaration it was imported from
                aliases.add(i);
                aliasRequests.add(new TscApiClient.Request("getAliasedSymbol", params("symbol", reference)));
            }
        }
        List<JsonNode> aliased = client.batch(aliasRequests);
        for (int i = 0; i < aliases.size(); i++) {
            JsonNode symbol = aliased.get(i);
            if (!symbol.isNull()) {
                references.set(aliases.get(i), TscResponse.value(TscResponse.member(symbol, "reference")));
                flags[aliases.get(i)] = TscResponse.member(symbol, "flags").getLongValue();
            }
        }
        List<Integer> named = new ArrayList<>();
        List<TscApiClient.Request> nameRequests = new ArrayList<>();
        for (int i = 0; i < references.size(); i++) {
            Object reference = references.get(i);
            if (reference != null) {
                named.add(i);
                nameRequests.add(new TscApiClient.Request("getFullyQualifiedName", params("symbol", reference)));
            }
        }
        @Nullable Resolved[] results = new Resolved[handles.size()];
        List<JsonNode> names = client.batch(nameRequests);
        for (int i = 0; i < named.size(); i++) {
            results[named.get(i)] = new Resolved(names.get(i).getStringValue(), flags[named.get(i)]);
        }
        resolved.addAll(Arrays.asList(results));
    }

    private Map<String, Object> params(String name, Object value) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("snapshot", snapshot);
        params.put("project", project);
        params.put(name, value);
        return params;
    }

    @Nullable Object literal(String handle) {
        return literals.get(handle);
    }

    @Nullable Resolved resolved(TscSourceFile file, int node) {
        if (file.is(node, "QualifiedName")) {
            return resolved(file, file.child(node, "right"));
        }
        if (file.is(node, PROPERTY_ACCESS_EXPRESSION)) {
            // a type that another declares, as Mapper.Mapping: the checker resolves it at its last name
            return resolved(file, file.child(node, "name"));
        }
        Integer index = file.is(node, IDENTIFIER) ? lookups.get(file.handle(node)) : null;
        Resolved found = index == null ? null : resolved.get(index);
        return found != null || !file.is(node, IDENTIFIER) ? found : typeWithoutValue(file, String.valueOf(file.text(node)));
    }

    // The interface a name refers to where it is no value, as in a decorator: the checker resolves it where the
    // file imports or declares it
    @Nullable Resolved typeWithoutValue(TscSourceFile file, String name) {
        for (int statement : file.list(file.root(), "statements")) {
            int declared = 0;
            if (file.is(statement, "InterfaceDeclaration")) {
                declared = file.child(statement, "name");
            } else if (file.is(statement, "ImportDeclaration")) {
                int clause = file.child(statement, "importClause");
                int bindings = clause == 0 ? 0 : file.child(clause, "namedBindings");
                for (int element : bindings == 0 || !file.is(bindings, "NamedImports") ? List.<Integer>of() : file.list(bindings, "elements")) {
                    if (name.equals(file.text(file.child(element, "name")))) {
                        declared = file.child(element, "name");
                    }
                }
            }
            if (declared != 0 && name.equals(file.text(declared))) {
                Integer index = lookups.get(file.handle(declared));
                return index == null ? null : resolved.get(index);
            }
        }
        return null;
    }

    static String javaName(String qualified) {
        // "java:jakarta.inject".Singleton is jakarta.inject.Singleton
        int end = qualified.indexOf('"', JAVA_MODULE.length());
        return end < 0 ? qualified.substring(JAVA_MODULE.length()) : qualified.substring(JAVA_MODULE.length(), end) + qualified.substring(end + 1);
    }

    /**
     * What a name refers to: the fully qualified name the checker gives its symbol, and the flags of the symbol.
     *
     * @param qualifiedName The checker's fully qualified symbol name
     * @param flags The TypeScript compiler symbol flags
     */
    record Resolved(String qualifiedName, long flags) {
    }
}
