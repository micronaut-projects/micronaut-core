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
import io.micronaut.core.naming.NameUtils;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.JavaImport;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.StaticCall;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscApiClient;
import io.micronaut.typescript.compiler.api.TscResponse;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Reads the {@link TypeScriptModel} of source files from the compiler.
 *
 * <p>The structure comes from the syntax tree. What a name refers to comes from the checker, asked for every name
 * of the application at once: a decorator resolves to the Java annotation its {@code java:} module declares, a type
 * name to a Java type, to another type of the application or to a type variable.</p>
 */
@Internal
final class TypeScriptModelExtractor {

    private static final long SYMBOL_CLASS = 1L << 5;
    // the annotations of a method Micronaut calls on an object it creates, or is done with
    private static final Set<String> CALLED_AT_CREATION = Set.of("jakarta.inject.Inject", "jakarta.annotation.PostConstruct", "jakarta.annotation.PreDestroy");
    private static final long SYMBOL_TYPE_PARAMETER = 1L << 18;
    private static final long SYMBOL_ALIAS = 1L << 21;
    // SymbolFlags.RegularEnum and ConstEnum
    private static final long SYMBOL_ENUM = 1L << 8 | 1L << 7;
    // SymbolFlags.Function, Class and TypeAlias: what the declarations of a Java type are, and the Required type is not
    private static final long SYMBOL_JAVA_TYPE = 1L << 4 | 1L << 5 | 1L << 19;
    private static final String JAVA_MODULE = "\"java:";
    private static final String JAVA_SCHEME = "java:";
    private static final String HELPER_MODULE = "\"micronaut\".";
    private static final String ANNOTATION_FUNCTION = "annotation";
    private static final String ANNOTATED_FUNCTION = "annotated";
    private static final String JAVA_INTERFACE_FUNCTION = "javaInterface";
    private static final String HELPER_MODULE_NAME = "micronaut";
    private static final String PROVIDED_FUNCTION = "provided";

    /** The types of the helper module, as the Java types they stand for. */
    private static final Map<String, String> HELPER_TYPES = Map.ofEntries(
        Map.entry("int", "int"),
        Map.entry("long", "long"),
        Map.entry("bytes", "byte[]"),
        Map.entry("JavaClass", "java.lang.Class"),
        Map.entry("JavaClassOf", "java.lang.Class"),
        Map.entry("JavaClassLiteral", "java.lang.Class"),
        Map.entry("JavaIterable", "java.lang.Iterable"),
        Map.entry("JavaCollection", "java.util.Collection"),
        Map.entry("JavaList", "java.util.List"),
        Map.entry("JavaSet", "java.util.Set"),
        Map.entry("JavaMap", "java.util.Map"),
        Map.entry("JavaOptional", "java.util.Optional"),
        Map.entry("JavaFuture", "java.util.concurrent.CompletionStage"),
        Map.entry("JavaPublisher", "org.reactivestreams.Publisher")
    );

    /** The types TypeScript and JavaScript define themselves, as the Java types they stand for. */
    private static final Set<String> ASYNC_ITERABLES = Set.of("AsyncGenerator", "AsyncIterable", "AsyncIterableIterator");
    private static final Set<String> FUNCTIONS = Set.of("FunctionDeclaration", "FunctionExpression", "ArrowFunction", "MethodDeclaration", "Constructor",
        "GetAccessor", "SetAccessor");
    // the methods that change an array, a Map or a Set, and what such a collection is declared as or created by
    private static final Set<String> MUTATORS = Set.of("push", "pop", "shift", "unshift", "splice", "sort", "reverse", "fill", "copyWithin",
        "set", "add", "delete", "clear");
    // a tag of a documentation comment that names what a method throws, in braces as JSDoc writes it or bare as TSDoc does
    private static final java.util.regex.Pattern THROWS_TAG = java.util.regex.Pattern.compile("(?m)^@throws\\s+(?:\\{\\s*([A-Za-z_$][\\w$.]*)\\s*\\}|([A-Za-z_$][\\w$.]*))");
    private static final java.util.regex.Pattern LOOP_LOCAL_TAG = java.util.regex.Pattern.compile("@LoopLocal\\b");
    private static final Set<String> COLLECTIONS = Set.of("Array", "Map", "Set", "WeakMap", "WeakSet");
    private static final java.util.regex.Pattern COLLECTION_TYPE = java.util.regex.Pattern.compile("(Array|ReadonlyArray|Map|Set|WeakMap|WeakSet)\\s*<.*", java.util.regex.Pattern.DOTALL);
    private static final Set<String> COMPARISONS = Set.of("EqualsEqualsToken", "EqualsEqualsEqualsToken", "ExclamationEqualsToken",
        "ExclamationEqualsEqualsToken", "LessThanEqualsToken", "GreaterThanEqualsToken");
    private static final String THROWABLE = "java.lang.Throwable";
    private static final String REQUIRED_SUFFIX = "." + io.micronaut.typescript.typings.JavaApiTypings.REQUIRED;
    private static final String REQUIRED_RENAMED_SUFFIX = "." + io.micronaut.typescript.typings.JavaApiTypings.REQUIRED_RENAMED;
    // the Java class the generated type of a TypeScript class that extends Error extends
    private static final String JS_ERROR = "io.micronaut.context.typescript.JsError";
    // the types of JavaScript that are a map with keys of any type, and not an object used as one
    private static final Set<String> KEYED_TYPES = Set.of("Map", "ReadonlyMap", "Set", "ReadonlySet");
    private static final Map<String, String> GLOBAL_TYPES = Map.ofEntries(
        Map.entry("Array", "java.util.List"),
        Map.entry("ReadonlyArray", "java.util.List"),
        Map.entry("Map", "java.util.Map"),
        Map.entry("ReadonlyMap", "java.util.Map"),
        Map.entry("Set", "java.util.Set"),
        Map.entry("ReadonlySet", "java.util.Set"),
        Map.entry("Promise", "java.util.concurrent.CompletionStage"),
        Map.entry("Date", "java.time.Instant"),
        Map.entry("String", "java.lang.String"),
        Map.entry("Number", "java.lang.Double"),
        Map.entry("Boolean", "java.lang.Boolean"),
        Map.entry("Object", "java.lang.Object"),
        // a Java exception is an Error to JavaScript, so that is what the type says of a value
        Map.entry("Error", THROWABLE),
        Map.entry("TypeError", THROWABLE),
        Map.entry("RangeError", THROWABLE),
        Map.entry("SyntaxError", THROWABLE),
        Map.entry("ReferenceError", THROWABLE),
        Map.entry("EvalError", THROWABLE),
        Map.entry("URIError", THROWABLE),
        Map.entry("AggregateError", THROWABLE)
    );

    private final TscApiClient client;
    private final long snapshot;
    private final String project;
    private final String sourceRoot;

    private final List<String> handles = new ArrayList<>();
    private final Map<String, Integer> lookups = new HashMap<>();
    private final Set<String> valueHandles = new HashSet<>();
    private final List<@Nullable Resolved> resolved = new ArrayList<>();
    private final Map<String, Object> literals = new HashMap<>();
    // The annotations the sources declare, by the name of their Java type
    private final Set<String> declaredAnnotations = new HashSet<>();
    // The aliases the sources declare for a type that is no object type, by the name a Java type of theirs would have
    private final Map<String, Alias> aliases = new HashMap<>();
    private final Set<String> expanding = new HashSet<>();

    /**
     * @param client The compiler
     * @param snapshot The snapshot the files belong to
     * @param project The project the files belong to
     * @param sourceRoot The directory Java packages start in
     */
    TypeScriptModelExtractor(TscApiClient client, long snapshot, String project, String sourceRoot) {
        this.client = client;
        this.snapshot = snapshot;
        this.project = project;
        this.sourceRoot = sourceRoot.endsWith("/") ? sourceRoot : sourceRoot + "/";
    }

    /**
     * Says that a name is an annotation, where no file that is read declares it as one: the declarations of a source
     * compiled before do not say what its model does.
     *
     * @param name The name of the Java type of the annotation
     */
    void declareAnnotation(String name) {
        declaredAnnotations.add(name);
    }

    List<Module> extract(List<TscSourceFile> files) {
        for (TscSourceFile file : files) {
            scan(file, file.root(), false, memberClassNames(file));
        }
        resolve();
        List<FileReader> readers = new ArrayList<>();
        for (TscSourceFile file : files) {
            FileReader reader = new FileReader(file);
            // a decorator may name an annotation that another file declares, and a signature an alias
            reader.findAnnotationDeclarations();
            reader.findAliases();
            readers.add(reader);
        }
        List<Module> modules = new ArrayList<>();
        for (FileReader reader : readers) {
            modules.add(reader.read());
        }
        return modules;
    }

    /** Notes every name the checker has to resolve: the names of types, and everything inside a decorator or the declaration of an annotation. */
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
            case "ExpressionWithTypeArguments" -> lookup(file, file.child(node, "expression"), false);
            // the class a field starts as an object of, which Java creates too where the class is data
            case "NewExpression" -> {
                int parent = file.parent(node);
                if ((file.is(parent, "PropertyDeclaration") || file.is(parent, "Parameter")) && file.list(node, "arguments").isEmpty()) {
                    lookupType(file, file.child(node, "expression"));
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
                int callee = file.child(node, "expression");
                if (file.is(callee, "Identifier") && (ANNOTATION_FUNCTION.equals(file.text(callee)) || ANNOTATED_FUNCTION.equals(file.text(callee))
                    || JAVA_INTERFACE_FUNCTION.equals(file.text(callee)))) {
                    decorator = true;
                } else if (file.is(file.parent(node), "PropertyDeclaration") && file.is(callee, "PropertyAccessExpression") && file.list(node, "arguments").isEmpty()) {
                    // the type whose static method a field starts as the result of, a builder of Java
                    lookupType(file, file.child(callee, "expression"));
                }
            }
            case "Identifier" -> {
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
                if (!file.is(initializer, "CallExpression") || !ANNOTATION_FUNCTION.equals(file.text(file.child(initializer, "expression")))) {
                    continue;
                }
                List<Integer> arguments = file.list(initializer, "arguments");
                String name = arguments.size() == 1 && file.is(arguments.get(0), "Identifier") ? file.text(arguments.get(0)) : null;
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
        if (file.is(node, "PropertyAccessExpression")) {
            // and a class that another declares, where a class extends it
            lookup(file, file.child(node, "name"), value);
            return;
        }
        if (!file.is(node, "Identifier")) {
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
        lookup(file, file.is(node, "PropertyAccessExpression") ? file.child(node, "name") : node, false);
    }

    private void resolve() {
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
        resolved.addAll(java.util.Arrays.asList(results));
    }

    private Map<String, Object> params(String name, Object value) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("snapshot", snapshot);
        params.put("project", project);
        params.put(name, value);
        return params;
    }

    /** The Java package of a file, from the directory it is in below the source root. */
    /**
     * @param value The value of a member of a union of string literals
     * @return The name of the constant of a Java enum that stands for it, or null if it has none
     */
    static @Nullable String constantName(String value) {
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (Character.isLetterOrDigit(character) && character < 128) {
                // a word that starts inside a name, as in looseFit, starts a word of the constant
                if (Character.isUpperCase(character) && i > 0 && Character.isLowerCase(value.charAt(i - 1))) {
                    name.append('_');
                }
                name.append(Character.toUpperCase(character));
            } else if (!name.isEmpty() && name.charAt(name.length() - 1) != '_') {
                name.append('_');
            }
        }
        while (!name.isEmpty() && name.charAt(name.length() - 1) == '_') {
            name.setLength(name.length() - 1);
        }
        if (name.isEmpty()) {
            return null;
        }
        return Character.isDigit(name.charAt(0)) ? "_" + name : name.toString();
    }

    // A type with its type variables replaced by what they stand for
    private static TypeReference substituted(TypeReference type, Map<String, TypeReference> bound) {
        if (type.typeVariable()) {
            TypeReference argument = bound.get(type.name());
            return argument == null ? type : type.nullable() ? argument.asNullable() : argument;
        }
        if (type.arguments().isEmpty()) {
            return type;
        }
        List<TypeReference> arguments = new ArrayList<>();
        type.arguments().forEach(argument -> arguments.add(substituted(argument, bound)));
        return new TypeReference(type.name(), arguments, false, type.nullable(), type.keyed());
    }

    private String packageOf(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        String root = sourceRoot.toLowerCase(Locale.ROOT);
        if (!lower.startsWith(root)) {
            return "";
        }
        String relative = fileName.substring(sourceRoot.length());
        int directory = relative.lastIndexOf('/');
        return directory < 0 ? "" : relative.substring(0, directory).replace('/', '.');
    }

    /**
     * The annotations a module puts on an interface or an alias of an object type.
     *
     * @param ofType Those of the type
     * @param ofProperties Those of its properties, by the name of the property
     */
    private record ShapeAnnotations(List<Annotation> ofType, Map<String, List<Annotation>> ofProperties) {
    }

    // What a name refers to: the fully qualified name the checker gives its symbol, and the flags of the symbol.
    private record Resolved(String qualifiedName, long flags) {
    }

    // The declaration of an alias, and the reader of the file it is written in
    private record Alias(FileReader reader, int declaration) {
    }

    /** Reads the types one file declares. */
    private final class FileReader {
        private final TscSourceFile file;
        private final String packageName;
        private final Set<String> localTypes = new HashSet<>();
        private final List<Type> inlineShapes = new ArrayList<>();
        // the annotations a module puts on an interface or an alias of an object type, by the name of the type
        private final Map<String, ShapeAnnotations> shapeAnnotations = new HashMap<>();
        // the calls that declare an annotation, by the name of the constant they are assigned to
        private final Map<String, Integer> annotationDeclarations = new LinkedHashMap<>();
        // the Java interfaces the module declares as constants, javaInterface(Default), with the call
        private final Map<String, Integer> interfaceDeclarations = new LinkedHashMap<>();
        // the classes whose properties are the members of an annotation, by the name of the annotation
        private final Map<String, Integer> memberClasses = new HashMap<>();
        // the class whose fields are being read
        private @Nullable String currentClass;
        // where each declaration is written, for the messages of the build
        private final Map<String, Integer> lines = new LinkedHashMap<>();
        private final Map<String, List<SuperArgument>> superArguments = new LinkedHashMap<>();
        private final Map<String, String> documentation = new LinkedHashMap<>();
        // the qualified names of the types the file imports from Java, by the name it gives them, once asked for
        private @Nullable Map<String, String> javaNames;

        FileReader(TscSourceFile file) {
            this.file = file;
            this.packageName = packageOf(file.fileName());
        }

        // An alias of an object type is a shape, which has a Java type. Any other alias is another way to write a
        // type, and stands for that type where a signature names it.
        void findAliases() {
            for (int statement : file.list(file.root(), "statements")) {
                String name = file.is(statement, "TypeAliasDeclaration") ? file.text(file.child(statement, "name")) : null;
                if (name != null && !writesObjectType(file.child(statement, "type")) && stringUnion(statement) == null) {
                    aliases.put(qualify(name), new Alias(this, statement));
                }
            }
        }

        /**
         * The values of an alias of a union of string literals, by the names of the constants that stand for them.
         * Such an alias is an enum to Java, as an enum with those values is. A value has the name Java would give a
         * constant: {@code loose-fit} is {@code LOOSE_FIT}. Null for any other declaration, and for a union whose
         * values have no names of their own, which is a string to Java.
         */
        private @Nullable Map<String, Object> stringUnion(int declaration) {
            if (!file.is(declaration, "TypeAliasDeclaration") || !file.list(declaration, "typeParameters").isEmpty()) {
                return null;
            }
            int union = file.child(declaration, "type");
            if (!file.is(union, "UnionType")) {
                return null;
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (int member : file.list(union, "types")) {
                int literal = file.is(member, "LiteralType") ? file.child(member, "literal") : 0;
                String value = literal != 0 && (file.is(literal, "StringLiteral") || file.is(literal, "NoSubstitutionTemplateLiteral")) ? file.text(literal) : null;
                String constant = value == null ? null : constantName(value);
                if (constant == null || values.putIfAbsent(constant, value) != null) {
                    return null;
                }
            }
            return values.size() < 2 ? null : values;
        }

        // An object type that has an index signature and nothing else, an object used as a map
        private boolean isDictionary(int node) {
            List<Integer> members = file.is(node, "TypeLiteral") ? file.list(node, "members") : List.of();
            return members.size() == 1 && file.is(members.get(0), "IndexSignature");
        }

        // An object type written in place is named after where it is written, which an alias is not
        private boolean writesObjectType(int node) {
            if (file.is(node, "TypeLiteral") && !isDictionary(node)) {
                return true;
            }
            for (int child : file.children(node)) {
                if (writesObjectType(child)) {
                    return true;
                }
            }
            return false;
        }

        /** The type an alias stands for with the given type arguments, or null if the name is that of no alias. */
        private @Nullable TypeReference aliased(String name, List<TypeReference> arguments) {
            Alias alias = aliases.get(name);
            if (alias == null) {
                return null;
            }
            if (!expanding.add(name)) {
                // an alias that names itself
                return TypeReference.OBJECT;
            }
            try {
                FileReader declaring = alias.reader();
                TypeReference written = declaring.type(declaring.file.child(alias.declaration(), "type"));
                Map<String, TypeReference> bound = new HashMap<>();
                List<Integer> parameters = declaring.file.list(alias.declaration(), "typeParameters");
                for (int i = 0; i < parameters.size(); i++) {
                    String parameter = declaring.file.text(declaring.file.child(parameters.get(i), "name"));
                    if (parameter != null) {
                        bound.put(parameter, i < arguments.size() ? arguments.get(i) : TypeReference.OBJECT);
                    }
                }
                return bound.isEmpty() ? written : substituted(written, bound);
            } finally {
                expanding.remove(name);
            }
        }

        void findAnnotationDeclarations() {
            for (int statement : file.list(file.root(), "statements")) {
                if (!file.is(statement, "VariableStatement")) {
                    continue;
                }
                for (int declaration : file.list(file.child(statement, "declarationList"), "declarations")) {
                    String name = file.text(file.child(declaration, "name"));
                    int initializer = file.child(declaration, "initializer");
                    if (name == null || !file.is(initializer, "CallExpression")) {
                        continue;
                    }
                    Resolved callee = resolved(file.child(initializer, "expression"));
                    if (callee != null && callee.qualifiedName().equals(HELPER_MODULE + JAVA_INTERFACE_FUNCTION)) {
                        interfaceDeclarations.put(name, initializer);
                        continue;
                    }
                    if (callee != null && callee.qualifiedName().equals(HELPER_MODULE + ANNOTATION_FUNCTION)) {
                        annotationDeclarations.put(name, initializer);
                        declaredAnnotations.add(qualify(name));
                        List<Integer> arguments = file.list(initializer, "arguments");
                        int members = arguments.size() == 1 && file.is(arguments.get(0), "Identifier") ? classDeclaration(file.text(arguments.get(0))) : 0;
                        if (members != 0) {
                            memberClasses.put(name, members);
                        }
                    }
                }
            }
        }

        /** The class a file declares under a name, or 0. */
        private int classDeclaration(@Nullable String name) {
            for (int statement : file.list(file.root(), "statements")) {
                if (file.is(statement, "ClassDeclaration") && name != null && name.equals(file.text(file.child(statement, "name")))) {
                    return statement;
                }
            }
            return 0;
        }

        private static Method asProtected(Method method) {
            return new Method(method.name(), method.isStatic(), method.isAbstract(), method.typeParameters(), method.parameters(), method.returnType(),
                method.annotations(), true, method.property(), method.thrown());
        }

        // What a constructor passes to super(), as far as it can be told without running the constructor
        private SuperArgument superArgument(int node, Method constructor) {
            String text = file.text(node);
            if (file.is(node, "Identifier") && text != null) {
                if (text.equals("undefined")) {
                    return new SuperArgument(SuperArgument.Kind.NULL, text);
                }
                boolean parameter = constructor.parameters().stream().anyMatch(declared -> declared.name().equals(text));
                return new SuperArgument(parameter ? SuperArgument.Kind.PARAMETER : SuperArgument.Kind.OTHER, text);
            }
            if ((file.is(node, "StringLiteral") || file.is(node, "NoSubstitutionTemplateLiteral")) && text != null) {
                return new SuperArgument(SuperArgument.Kind.STRING, text);
            }
            if (file.is(node, "NumericLiteral") && text != null) {
                return new SuperArgument(SuperArgument.Kind.NUMBER, text);
            }
            if (file.is(node, "PrefixUnaryExpression") && "-".equals(file.operatorName(node))) {
                int operand = file.child(node, "operand");
                if (file.is(operand, "NumericLiteral") && file.text(operand) != null) {
                    return new SuperArgument(SuperArgument.Kind.NUMBER, "-" + file.text(operand));
                }
            }
            if (file.is(node, "TrueKeyword") || file.is(node, "FalseKeyword")) {
                return new SuperArgument(SuperArgument.Kind.BOOLEAN, String.valueOf(file.is(node, "TrueKeyword")));
            }
            if (file.is(node, "NullKeyword")) {
                return new SuperArgument(SuperArgument.Kind.NULL, "null");
            }
            return new SuperArgument(SuperArgument.Kind.OTHER, file.sourceText(node).strip());
        }

        // Notes the documentation comment of a declaration: the last one written before it. The compiler hands it
        // over as a node of the declaration.
        private void document(String key, int node) {
            int comment = 0;
            for (int child : node == 0 ? List.<Integer>of() : file.children(node)) {
                if (file.is(child, "JSDoc")) {
                    comment = child;
                }
            }
            if (comment != 0) {
                String text = TypeScriptDocumentation.clean(file.sourceText(comment));
                if (!text.isEmpty()) {
                    documentation.putIfAbsent(key, text);
                }
            }
        }

        // Whether the documentation comment of a declaration carries the tag @LoopLocal
        private boolean isLoopLocal(int node) {
            for (int child : file.children(node)) {
                if (file.is(child, "JSDoc") && LOOP_LOCAL_TAG.matcher(file.sourceText(child)).find()) {
                    return true;
                }
            }
            return false;
        }

        // and that of a method or a constructor, with the comments its parameters have of their own
        private void documentCallable(String key, int member) {
            document(key, member);
            for (int parameter : file.list(member, "parameters")) {
                int name = file.child(parameter, "name");
                if (file.is(name, "Identifier")) {
                    document(key + "(" + file.text(name) + ")", parameter);
                }
            }
        }

        // Notes the line a declaration starts on: the first line after what comes before it that is not blank
        private void mark(String key, int node) {
            if (node == 0) {
                return;
            }
            String text = file.text();
            int offset = Math.min(file.pos(node), text.length());
            while (offset < text.length() && Character.isWhitespace(text.charAt(offset))) {
                offset++;
            }
            int line = 1;
            for (int i = 0; i < offset; i++) {
                if (text.charAt(i) == '\n') {
                    line++;
                }
            }
            lines.putIfAbsent(key, line);
        }

        private String qualify(String name) {
            return packageName.isEmpty() ? name : packageName + "." + name;
        }

        Module read() {
            List<Integer> declarations = new ArrayList<>();
            for (int statement : file.list(file.root(), "statements")) {
                if (memberClasses.containsValue(statement)) {
                    // the declaration of an annotation, not a type of the application
                    continue;
                }
                // an alias of an object type is a shape with a name, as an interface is, and one of a union of
                // string literals is an enum
                boolean shapeAlias = file.is(statement, "TypeAliasDeclaration") && file.is(file.child(statement, "type"), "TypeLiteral")
                    && !isDictionary(file.child(statement, "type"));
                if (file.is(statement, "ClassDeclaration") || file.is(statement, "InterfaceDeclaration") || file.is(statement, "EnumDeclaration") || shapeAlias
                    || stringUnion(statement) != null) {
                    declarations.add(statement);
                    String name = file.text(file.child(statement, "name"));
                    if (name != null) {
                        localTypes.add(name);
                    }
                }
            }
            findShapeAnnotations();
            List<Type> types = new ArrayList<>();
            annotationDeclarations.forEach((name, call) -> types.add(annotationType(name, call)));
            interfaceDeclarations.forEach((name, call) -> types.add(javaInterfaceType(name, call)));
            for (int declaration : declarations) {
                String name = file.text(file.child(declaration, "name"));
                if (name != null) {
                    mark(name, file.child(declaration, "name"));
                    document(name, declaration);
                    Map<String, Object> union = stringUnion(declaration);
                    if (union != null) {
                        types.add(new Type(packageName, name, TypeKind.UNION, List.of(), null, List.of(), List.of(), null, List.of(), List.copyOf(union.keySet()), union,
                            exportName(declaration, name), List.of()));
                    } else if (file.is(declaration, "TypeAliasDeclaration")) {
                        types.add(new Type(packageName, name, TypeKind.INTERFACE, typeParameters(declaration), null, List.of(), shapeAnnotations(name, List.of()), null,
                            List.of(), List.of(), Map.of(), exportName(declaration, name), properties(file.child(declaration, "type"), name)));
                    } else {
                        types.add(file.is(declaration, "EnumDeclaration") ? enumType(declaration, name) : type(declaration, name));
                    }
                }
            }
            // the object types that signatures write in place, which the declarations above came across
            types.addAll(inlineShapes);
            return new Module(file.fileName(), packageName, merged(types), reassignedVariables(), javaImports(), lines, superArguments, documentation);
        }

        /**
         * Reads the calls that put annotations on an interface or an alias of an object type, which can carry no
         * decorator: {@code annotated<Book>({ title: NotBlank })}, a statement at the top of the module, with the
         * annotations of the type before those of its properties where it has any.
         */
        private void findShapeAnnotations() {
            for (int statement : file.list(file.root(), "statements")) {
                int call = file.is(statement, "ExpressionStatement") ? file.child(statement, "expression") : 0;
                Resolved callee = file.is(call, "CallExpression") ? resolved(file.child(call, "expression")) : null;
                List<Integer> typeArguments = file.list(call, "typeArguments");
                if (callee == null || !callee.qualifiedName().equals(HELPER_MODULE + ANNOTATED_FUNCTION) || typeArguments.size() != 1
                    || !file.is(typeArguments.get(0), "TypeReference")) {
                    continue;
                }
                String name = file.text(file.child(typeArguments.get(0), "typeName"));
                if (name == null) {
                    continue;
                }
                String kind = declaredKind(name);
                if (!"InterfaceDeclaration".equals(kind) && !"TypeAliasDeclaration".equals(kind)) {
                    throw new TypeScriptCompilationException(List.of(file.fileName() + ": annotated() puts annotations on an interface or an alias that the same module declares, and ["
                        + name + "] is " + (kind == null ? "declared by another: call it there" : "a class, which carries its annotations as decorators") + ": " + file.sourceText(call).strip()));
                }
                List<Annotation> ofType = new ArrayList<>();
                Map<String, List<Annotation>> ofProperties = new LinkedHashMap<>();
                for (int argument : file.list(call, "arguments")) {
                    if (!file.is(argument, "ObjectLiteralExpression")) {
                        ofType.addAll(annotationsOf(argument));
                        continue;
                    }
                    for (int property : file.list(argument, "properties")) {
                        String propertyName = file.is(property, "PropertyAssignment") ? file.text(file.child(property, "name")) : null;
                        if (propertyName != null) {
                            ofProperties.computeIfAbsent(propertyName, ignored -> new ArrayList<>()).addAll(annotationsOf(file.child(property, "initializer")));
                        }
                    }
                }
                ShapeAnnotations known = shapeAnnotations.get(name);
                if (known != null) {
                    // a second call for the type adds to the first
                    ofType.addAll(0, known.ofType());
                    known.ofProperties().forEach((property, annotations) -> ofProperties.computeIfAbsent(property, ignored -> new ArrayList<>()).addAll(0, annotations));
                }
                shapeAnnotations.put(name, new ShapeAnnotations(ofType, ofProperties));
            }
        }

        // What declares a name at the top of the module, or null where nothing does
        private @Nullable String declaredKind(String name) {
            for (int statement : file.list(file.root(), "statements")) {
                String kind = file.kindName(statement);
                if (Set.of("InterfaceDeclaration", "TypeAliasDeclaration", "ClassDeclaration").contains(kind) && name.equals(file.text(file.child(statement, "name")))) {
                    return kind;
                }
            }
            return null;
        }

        // One annotation, or several in an array
        private List<Annotation> annotationsOf(int expression) {
            List<Annotation> annotations = new ArrayList<>();
            for (int written : file.is(expression, "ArrayLiteralExpression") ? file.list(expression, "elements") : List.of(expression)) {
                Annotation annotation = annotation(written);
                if (annotation != null) {
                    annotations.add(annotation);
                }
            }
            return annotations;
        }

        private List<Annotation> shapeAnnotations(String name, List<Annotation> written) {
            ShapeAnnotations added = shapeAnnotations.get(name);
            if (added == null || added.ofType().isEmpty()) {
                return written;
            }
            List<Annotation> all = new ArrayList<>(written);
            all.addAll(added.ofType());
            return all;
        }

        /**
         * An object type written in place, as in {@code find(): { title: string }}, is a shape as an interface or an
         * alias is: data with the properties it declares. It has no name, so it is given one, from where it is
         * written: the type that declares it, the method, then the parameter or {@code Result} for what the method
         * returns, and the property for a type written inside another. A type with anything but properties, or one
         * that names a type variable of what surrounds it, is left to be whatever the engine makes of it.
         */
        private TypeReference inlineShape(int node) {
            List<Integer> members = file.list(node, "members");
            if (isDictionary(node)) {
                return TypeReference.of("java.util.Map", TypeReference.of("java.lang.String"), type(file.child(members.get(0), "type")));
            }
            if (members.isEmpty()) {
                return TypeReference.OBJECT;
            }
            for (int member : members) {
                int memberName = file.child(member, "name");
                if (!file.is(member, "PropertySignature") || !(file.is(memberName, "Identifier") || file.is(memberName, "StringLiteral"))) {
                    return TypeReference.OBJECT;
                }
            }
            String name = inlineName(node);
            if (name == null || !SourceVersion.isIdentifier(name)) {
                return TypeReference.OBJECT;
            }
            String unique = name;
            for (int number = 2; localTypes.contains(unique); number++) {
                unique = name + number;
            }
            localTypes.add(unique);
            List<Field> fields = properties(node, unique);
            for (Field field : fields) {
                if (mentionsTypeVariable(field.type())) {
                    localTypes.remove(unique);
                    return TypeReference.OBJECT;
                }
            }
            mark(unique, node);
            inlineShapes.add(new Type(packageName, unique, TypeKind.INTERFACE, List.of(), null, List.of(), List.of(), null, List.of(), List.of(), Map.of(), null, fields));
            return TypeReference.of((packageName.isEmpty() ? "" : packageName + ".") + unique);
        }

        private static boolean mentionsTypeVariable(TypeReference type) {
            return type.typeVariable() || type.arguments().stream().anyMatch(FileReader::mentionsTypeVariable);
        }

        // The name of an object type written in place, from the declarations it is written inside
        private @Nullable String inlineName(int node) {
            StringBuilder name = new StringBuilder();
            int inner = node;
            int current = file.parent(node);
            for (int depth = 0; current > 0 && depth < 64; depth++) {
                String kind = file.kindName(current);
                if (kind != null) {
                    switch (kind) {
                        case "Parameter", "PropertySignature", "PropertyDeclaration" -> name.insert(0, capitalized(file.text(file.child(current, "name"))));
                        case "MethodDeclaration", "MethodSignature" -> {
                            if (file.child(current, "type") == inner) {
                                name.insert(0, "Result");
                            }
                            name.insert(0, capitalized(file.text(file.child(current, "name"))));
                        }
                        case "ClassDeclaration", "InterfaceDeclaration", "TypeAliasDeclaration" -> {
                            String declaring = file.text(file.child(current, "name"));
                            return declaring == null ? null : declaring + name;
                        }
                        default -> {
                            // what only wraps the type: an array, a union with null, a type argument
                        }
                    }
                }
                inner = current;
                current = file.parent(current);
            }
            return null;
        }

        private static String capitalized(@Nullable String text) {
            return text == null || text.isEmpty() ? "" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }

        /**
         * Merges an interface into the class of the same name, as the compiler does. It is how a class says that it
         * has the members of an interface without writing them: what the interface extends, the class implements.
         * A method the interface declares itself, and the class does not write, is one an abstract class leaves to
         * the framework. A class that is not abstract stays as it is: the method is declared and nothing more, as it
         * is to the compiler.
         */
        private static List<Type> merged(List<Type> types) {
            Map<String, Type> classes = new LinkedHashMap<>();
            for (Type type : types) {
                if (type.isClass()) {
                    classes.putIfAbsent(type.name(), type);
                }
            }
            List<Type> result = new ArrayList<>(types.size());
            boolean changed = false;
            for (Type type : types) {
                Type merges = type.kind() == TypeKind.INTERFACE ? classes.get(type.name()) : null;
                if (merges == null) {
                    result.add(type);
                    continue;
                }
                changed = true;
                List<TypeReference> interfaces = new ArrayList<>(merges.interfaces());
                for (TypeReference extended : type.interfaces()) {
                    if (!interfaces.contains(extended)) {
                        interfaces.add(extended);
                    }
                }
                List<Method> methods = new ArrayList<>(merges.methods());
                boolean isAbstract = merges.kind() == TypeKind.ABSTRACT_CLASS;
                for (Method declared : type.methods()) {
                    if (isAbstract && methods.stream().noneMatch(method -> method.name().equals(declared.name()))) {
                        methods.add(declared);
                    }
                }
                classes.put(type.name(), new Type(merges.packageName(), merges.name(), isAbstract ? TypeKind.ABSTRACT_CLASS : TypeKind.CLASS, merges.typeParameters(),
                    merges.superclass(), interfaces, merges.annotations(), merges.constructor(), methods, merges.enumConstants(), merges.memberDefaults(),
                    merges.exportName(), merges.fields()));
            }
            if (!changed) {
                return types;
            }
            result.replaceAll(type -> type.isClass() ? classes.getOrDefault(type.name(), type) : type);
            return result;
        }

        private Type enumType(int declaration, String name) {
            List<Integer> members = new ArrayList<>();
            List<String> written = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                String memberName = file.text(file.child(member, "name"));
                if (memberName != null) {
                    members.add(member);
                    written.add(memberName);
                }
            }
            // A member is written as a name of TypeScript is, Plain or ExtraLarge, and a constant of Java as PLAIN
            // and EXTRA_LARGE. Where two members would be one constant, each keeps the name it has.
            List<String> constants = new ArrayList<>();
            for (String memberName : written) {
                String constant = constantName(memberName);
                if (constant == null || constants.contains(constant)) {
                    constants = written;
                    break;
                }
                constants.add(constant);
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < members.size(); i++) {
                String constant = constants.get(i);
                Object value = literals.get(file.handle(file.child(members.get(i), "name")));
                if (value instanceof String || value instanceof Number) {
                    values.put(constant, value);
                }
                document(name + "." + constant, members.get(i));
            }
            return new Type(packageName, name, TypeKind.ENUM, List.of(), null, List.of(), List.of(), null, List.of(), List.copyOf(constants), values,
                exportName(declaration, name), List.of());
        }

        private Type type(int declaration, String name) {
            boolean isInterface = file.is(declaration, "InterfaceDeclaration");
            TypeReference superclass = null;
            List<TypeReference> interfaces = new ArrayList<>();
            for (int clause : file.list(declaration, "heritageClauses")) {
                boolean implementsClause = (file.bits(clause) & 1) != 0;
                for (int heritage : file.list(clause, "types")) {
                    // the class a class extends is an expression, every other supertype is a type reference
                    int supertype = file.is(heritage, "TypeReference") ? file.child(heritage, "typeName") : file.child(heritage, "expression");
                    TypeReference reference = named(supertype, file.list(heritage, "typeArguments"));
                    if (reference == null) {
                        continue;
                    }
                    if (isInterface || implementsClause) {
                        interfaces.add(reference);
                    } else {
                        // a class that extends Error is an exception to Java, which has a base class for them
                        superclass = reference.name().equals(THROWABLE) ? TypeReference.of(JS_ERROR) : reference;
                    }
                }
            }
            Method constructor = null;
            List<Method> methods = new ArrayList<>();
            List<Method> accessors = new ArrayList<>();
            List<Integer> constructorSignatures = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                // A protected method is kept for the case that it overrides a method of a Java class, which Java
                // then calls. Nothing else that is private or protected is of interest to Java, but for the
                // constructor: it says what an object of the class is created with, whoever may write new, and
                // the object JavaScript has is created with that whether Micronaut or a static method asks for it.
                // A method Micronaut calls as it creates the object is called whoever else may, and Java has it public.
                boolean calledAtCreation = file.is(member, "MethodDeclaration")
                    && annotations(member).stream().anyMatch(annotation -> CALLED_AT_CREATION.contains(annotation.name()));
                boolean isProtected = !calledAtCreation && has(member, "ProtectedKeyword");
                if (!file.is(member, "Constructor") && !calledAtCreation && (has(member, "PrivateKeyword") || isProtected && !file.is(member, "MethodDeclaration"))) {
                    continue;
                }
                if (file.is(member, "Constructor")) {
                    if (file.child(member, "body") == 0) {
                        // an overload signature, which is another constructor to Java where it leaves out parameters of the body
                        constructorSignatures.add(member);
                        continue;
                    }
                    Map<String, Object> defaults = new LinkedHashMap<>();
                    file.list(member, "parameters").forEach(parameter -> initialValue(defaults, parameter));
                    constructor = TypeScriptConstructors.withDefaults(method(member, "constructor", false), annotations(declaration), defaults);
                    mark(name + ".constructor", member);
                    documentCallable(name + ".constructor", member);
                    for (int statement : file.list(file.child(member, "body"), "statements")) {
                        int call = file.is(statement, "ExpressionStatement") ? file.child(statement, "expression") : 0;
                        if (file.is(call, "CallExpression") && file.is(file.child(call, "expression"), "SuperKeyword")) {
                            List<SuperArgument> passed = new ArrayList<>();
                            for (int argument : file.list(call, "arguments")) {
                                passed.add(superArgument(argument, constructor));
                            }
                            superArguments.put(name, passed);
                        }
                    }
                } else if (!isInterface && file.is(member, "MethodDeclaration") && file.child(member, "body") == 0 && !has(member, "AbstractKeyword")) {
                    // an overload signature: what callers see of the method that follows it, which is the one the
                    // class writes, and which stands for every Java method of its name the class implements
                    continue;
                } else if (file.is(member, "MethodDeclaration") || file.is(member, "MethodSignature")) {
                    int methodName = file.child(member, "name");
                    String text = file.is(methodName, "Identifier") ? file.text(methodName) : null;
                    if (text != null) {
                        methods.add(isProtected ? asProtected(method(member, text, false)) : method(member, text, isInterface));
                        mark(name + "." + text, methodName);
                        documentCallable(name + "." + text, member);
                    }
                } else if (file.is(member, "GetAccessor") || file.is(member, "SetAccessor")) {
                    // A property written as an accessor is a method to Java, named as Java names the getter or the
                    // setter of the property, which reads or writes the property of the JavaScript object
                    int accessorName = file.child(member, "name");
                    String text = file.is(accessorName, "Identifier") ? file.text(accessorName) : null;
                    if (text != null) {
                        boolean getter = file.is(member, "GetAccessor");
                        Method written = method(member, text, isInterface);
                        TypeReference read = written.returnType();
                        String javaName = getter ? NameUtils.getterNameFor(text, read.name().equals("boolean") && !read.nullable()) : NameUtils.setterNameFor(text);
                        accessors.add(new Method(javaName, written.isStatic(), written.isAbstract(), List.of(), written.parameters(),
                            getter ? read : TypeReference.VOID, written.annotations(), false, text));
                        mark(name + "." + javaName, accessorName);
                        documentCallable(name + "." + javaName, member);
                    }
                }
            }
            for (Method accessor : accessors) {
                // a method the class writes under the name Java gives the accessor is the method of that name
                if (methods.stream().noneMatch(method -> method.name().equals(accessor.name()) && method.parameters().size() == accessor.parameters().size())) {
                    methods.add(accessor);
                }
            }
            List<Method> otherConstructors = new ArrayList<>();
            if (constructor != null && !isInterface) {
                Set<Integer> counts = new HashSet<>();
                constructorSignatures.forEach(signature -> counts.add(file.list(signature, "parameters").size()));
                constructor = TypeScriptConstructors.withOthers(constructor, counts, otherConstructors);
            }
            // a class with a method the framework provides is not complete without the framework
            boolean isAbstractClass = has(declaration, "AbstractKeyword") || methods.stream().anyMatch(method -> method.isAbstract() && !method.isStatic());
            TypeKind kind = isInterface ? TypeKind.INTERFACE : isAbstractClass ? TypeKind.ABSTRACT_CLASS : TypeKind.CLASS;
            return new Type(packageName, name, kind, typeParameters(declaration), superclass, interfaces,
                isInterface ? shapeAnnotations(name, annotations(declaration)) : annotations(declaration), constructor, methods, List.of(),
                isInterface ? Map.of() : initialValues(declaration),
                exportName(declaration, name), isInterface ? properties(declaration, name) : fields(declaration), List.copyOf(otherConstructors));
        }

        /**
         * What the fields of a class start as, where that is written as a literal: {@code limit: int = 10}, or
         * {@code constructor(public axles: int = 2)}. Java creates the object of a data class too, when it binds the
         * configuration to one or instantiates one through its introspection, and gives the field that value then.
         */
        private Map<String, Object> initialValues(int declaration) {
            Map<String, Object> values = new LinkedHashMap<>();
            for (int member : file.list(declaration, "members")) {
                if (file.is(member, "PropertyDeclaration") && !has(member, "StaticKeyword")) {
                    initialValue(values, member);
                } else if (file.is(member, "Constructor")) {
                    for (int parameter : file.list(member, "parameters")) {
                        if (has(parameter, "PublicKeyword") || has(parameter, "PrivateKeyword") || has(parameter, "ProtectedKeyword") || has(parameter, "ReadonlyKeyword")) {
                            initialValue(values, parameter);
                        }
                    }
                }
            }
            return values;
        }

        private void initialValue(Map<String, Object> values, int declaration) {
            String name = file.text(file.child(declaration, "name"));
            int initializer = file.child(declaration, "initializer");
            if (name == null || initializer == 0) {
                return;
            }
            boolean negative = file.is(initializer, "PrefixUnaryExpression") && file.is(file.child(initializer, "operand"), "NumericLiteral")
                && String.valueOf(file.sourceText(initializer)).strip().startsWith("-");
            switch (negative ? "NumericLiteral" : file.kindName(initializer)) {
                case "StringLiteral", "NoSubstitutionTemplateLiteral", "NumericLiteral", "TrueKeyword", "FalseKeyword" -> values.put(name, value(initializer));
                case "NewExpression" -> {
                    // an object of a class created with nothing, which Java can create too where the class is data
                    int created = file.child(initializer, "expression");
                    String type = file.list(initializer, "arguments").isEmpty() && (file.is(created, "Identifier") || file.is(created, "PropertyAccessExpression"))
                        ? typeName(created) : null;
                    if (type != null) {
                        values.put(name, new ClassValue(type));
                    }
                }
                case "CallExpression" -> {
                    // what a static method of a Java type returns, which Java can call too
                    int callee = file.child(initializer, "expression");
                    Resolved owner = file.is(callee, "PropertyAccessExpression") && file.list(initializer, "arguments").isEmpty()
                        ? resolved(file.child(callee, "expression")) : null;
                    String method = file.text(file.child(callee, "name"));
                    if (owner != null && method != null && file.is(declaration, "PropertyDeclaration") && owner.qualifiedName().startsWith(JAVA_MODULE)) {
                        values.put(name, new StaticCall(javaName(owner.qualifiedName()), method));
                    }
                }
                default -> {
                    // anything else is worked out when the object is created, which only JavaScript does
                }
            }
        }

        /** The properties an interface or an object type declares. A method written as a property is one too. */
        private List<Field> properties(int declaration, String owner) {
            List<Field> properties = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                int memberName = file.child(member, "name");
                String name = file.is(member, "PropertySignature") && (file.is(memberName, "Identifier") || file.is(memberName, "StringLiteral")) ? file.text(memberName) : null;
                if (name != null) {
                    document(owner + "." + name, member);
                    ShapeAnnotations added = shapeAnnotations.get(owner);
                    properties.add(new Field(name, fieldType(member), false, has(member, "ReadonlyKeyword"), true, false, false,
                        added == null ? List.of() : List.copyOf(added.ofProperties().getOrDefault(name, List.of()))));
                }
            }
            return properties;
        }

        /** The name a declaration is exported with: by its own modifiers, or by an export statement of the file. */
        private @Nullable String exportName(int declaration, String name) {
            if (has(declaration, "ExportKeyword")) {
                return has(declaration, "DefaultKeyword") ? "default" : name;
            }
            for (int statement : file.list(file.root(), "statements")) {
                if (file.is(statement, "ExportAssignment")) {
                    int expression = file.child(statement, "expression");
                    if (file.is(expression, "Identifier") && name.equals(file.text(expression))) {
                        return "default";
                    }
                } else if (file.is(statement, "ExportDeclaration") && file.child(statement, "moduleSpecifier") == 0) {
                    for (int specifier : file.list(file.child(statement, "exportClause"), "elements")) {
                        int local = file.child(specifier, "propertyName");
                        int exported = file.child(specifier, "name");
                        if (name.equals(file.text(local != 0 ? local : exported))) {
                            return file.text(exported);
                        }
                    }
                }
            }
            return null;
        }

        /** The fields of a class and the properties its constructor declares, with whether a method assigns them. */
        private List<Field> fields(int declaration) {
            Set<String> assigned = new HashSet<>();
            Set<String> mutated = new HashSet<>();
            currentClass = file.text(file.child(declaration, "name"));
            for (int member : file.list(declaration, "members")) {
                // what the constructor assigns is how the object starts, not a change to it
                if (!file.is(member, "Constructor")) {
                    assignments(member, assigned, mutated, true, true, Set.of());
                }
            }
            List<Field> fields = new ArrayList<>();
            for (int member : file.list(declaration, "members")) {
                if (file.is(member, "PropertyDeclaration")) {
                    String name = file.text(file.child(member, "name"));
                    if (name != null) {
                        mark(currentClass + "." + name, file.child(member, "name"));
                        document(currentClass + "." + name, member);
                        fields.add(new Field(name, fieldType(member), has(member, "StaticKeyword"), has(member, "ReadonlyKeyword"), isPublic(member) && !name.startsWith("#"),
                            assigned.contains(name) || mutated.contains(name) && holdsCollection(member), false, annotations(member)));
                    }
                } else if (file.is(member, "Constructor")) {
                    for (int parameter : file.list(member, "parameters")) {
                        String name = file.text(file.child(parameter, "name"));
                        boolean property = has(parameter, "PublicKeyword") || has(parameter, "PrivateKeyword") || has(parameter, "ProtectedKeyword") || has(parameter, "ReadonlyKeyword");
                        if (property && name != null) {
                            fields.add(new Field(name, fieldType(parameter), false, has(parameter, "ReadonlyKeyword"), isPublic(parameter), assigned.contains(name) || mutated.contains(name) && holdsCollection(parameter), true, annotations(parameter)));
                        }
                    }
                }
            }
            return fields;
        }

        private boolean isPublic(int declaration) {
            return !has(declaration, "PrivateKeyword") && !has(declaration, "ProtectedKeyword");
        }

        // The type a field or a parameter is declared with. One declared without a type has the type of the literal it
        // starts as, and is otherwise any object: the build reads what is written, and infers nothing.
        private TypeReference fieldType(int declaration) {
            int typeNode = file.child(declaration, "type");
            TypeReference type;
            if (typeNode != 0) {
                type = type(typeNode);
            } else {
                int initializer = file.child(declaration, "initializer");
                type = switch (initializer == 0 ? "" : file.kindName(initializer)) {
                    case "StringLiteral", "NoSubstitutionTemplateLiteral", "TemplateExpression" -> TypeReference.of("java.lang.String");
                    case "NumericLiteral" -> TypeReference.of("double");
                    case "TrueKeyword", "FalseKeyword" -> TypeReference.of("boolean");
                    default -> TypeReference.OBJECT;
                };
            }
            // a parameter says that it may be left out with a token of its own, a field with the one that follows its name
            boolean optional = file.child(declaration, "questionToken") != 0 || file.is(file.child(declaration, "postfixToken"), "QuestionToken");
            return optional ? type.asNullable() : type;
        }

        /**
         * The names the file imports from Java. An import that says it is of a type only is left out, as the compiler
         * leaves it out of the JavaScript; one that is only used as a type is kept, since only the checker can tell.
         */
        private List<JavaImport> javaImports() {
            List<JavaImport> imports = new ArrayList<>();
            for (int statement : file.list(file.root(), "statements")) {
                String specifier = file.is(statement, "ImportDeclaration") ? file.text(file.child(statement, "moduleSpecifier")) : null;
                int clause = file.child(statement, "importClause");
                if (specifier == null || !specifier.startsWith(JAVA_SCHEME) || clause == 0 || isTypeOnly(clause)) {
                    continue;
                }
                for (int element : file.list(file.child(clause, "namedBindings"), "elements")) {
                    int imported = file.child(element, "propertyName");
                    String name = file.text(imported != 0 ? imported : file.child(element, "name"));
                    if (name != null && !isTypeOnly(element)) {
                        imports.add(new JavaImport(specifier.substring(JAVA_SCHEME.length()), name));
                    }
                }
            }
            return imports;
        }

        // an import clause or an import specifier that starts with the type keyword
        private boolean isTypeOnly(int node) {
            String text = file.sourceText(node).strip();
            return text.startsWith("type ") && !text.startsWith("type as ") && !text.startsWith("type,") && !text.startsWith("type from");
        }

        /** The variables of the module that a function assigns, other than the ones a function declares again. */
        private List<String> reassignedVariables() {
            Map<String, Integer> declared = new LinkedHashMap<>();
            for (int statement : file.list(file.root(), "statements")) {
                if (file.is(statement, "VariableStatement") && !isLoopLocal(statement)) {
                    // a variable whose documentation is tagged @LoopLocal is meant to have a value for each loop, as a
                    // field marked so is: a variable takes no decorator
                    for (int declaration : file.list(file.child(statement, "declarationList"), "declarations")) {
                        String name = file.is(file.child(declaration, "name"), "Identifier") ? file.text(file.child(declaration, "name")) : null;
                        if (name != null && !annotationDeclarations.containsKey(name)) {
                            declared.put(name, declaration);
                        }
                    }
                }
            }
            if (declared.isEmpty()) {
                return List.of();
            }
            Set<String> assigned = new HashSet<>();
            Set<String> mutated = new HashSet<>();
            assignments(file.root(), assigned, mutated, false, false, Set.of());
            return declared.entrySet().stream()
                .filter(variable -> assigned.contains(variable.getKey()) || mutated.contains(variable.getKey()) && holdsCollection(variable.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        }

        /**
         * Collects what is assigned under a node: the names of the fields of {@code this}, or the names of variables
         * that no enclosing function declares. Only an assignment inside a function counts for a variable, since what
         * a module assigns as it is loaded is how the variable starts. What a method changes in a collection one holds is
         * collected apart, since only one that holds a collection of JavaScript changes by it.
         */
        private void assignments(int node, Set<String> assigned, Set<String> mutated, boolean ofThis, boolean inFunction, Set<String> shadowed) {
            Set<String> hidden = shadowed;
            boolean inside = inFunction;
            if (!ofThis && FUNCTIONS.contains(file.kindName(node))) {
                hidden = new HashSet<>(shadowed);
                declaredNames(node, hidden, true);
                inside = true;
            }
            int target = 0;
            int changed = 0;
            if (file.is(node, "BinaryExpression")) {
                String operator = file.kindName(file.child(node, "operatorToken"));
                if (operator.endsWith("EqualsToken") && !COMPARISONS.contains(operator)) {
                    target = file.child(node, "left");
                    if (file.is(target, "ElementAccessExpression")) {
                        // an element of what the field holds: items[i] = item, cache[key] = value
                        changed = file.child(target, "expression");
                        target = 0;
                    }
                }
            } else if (file.is(node, "PrefixUnaryExpression") || file.is(node, "PostfixUnaryExpression")) {
                String operator = file.operatorName(node);
                if ("PlusPlusToken".equals(operator) || "MinusMinusToken".equals(operator)) {
                    target = file.child(node, "operand");
                    if (file.is(target, "ElementAccessExpression")) {
                        changed = file.child(target, "expression");
                        target = 0;
                    }
                }
            } else if (file.is(node, "CallExpression")) {
                // a method that changes a collection: items.push(item), names.set(key, name)
                int callee = file.child(node, "expression");
                if (file.is(callee, "PropertyAccessExpression") && MUTATORS.contains(file.text(file.child(callee, "name")))) {
                    changed = file.child(callee, "expression");
                }
            } else if (file.is(node, "DeleteExpression") && file.is(file.child(node, "expression"), "ElementAccessExpression")) {
                changed = file.child(file.child(node, "expression"), "expression");
            }
            String name = assignedName(target, ofThis, inside);
            if (name != null && !hidden.contains(name)) {
                assigned.add(name);
            }
            String collection = assignedName(changed, ofThis, inside);
            if (collection != null && !hidden.contains(collection)) {
                mutated.add(collection);
            }
            for (int child : file.children(node)) {
                assignments(child, assigned, mutated, ofThis, inside, hidden);
            }
        }

        // The field of this or the class, or the variable, that an expression names, or null
        private @Nullable String assignedName(int target, boolean ofThis, boolean inside) {
            if (target == 0) {
                return null;
            }
            if (ofThis && file.is(target, "PropertyAccessExpression") && isSelf(file.child(target, "expression"))) {
                return file.text(file.child(target, "name"));
            }
            if (!ofThis && inside && file.is(target, "Identifier")) {
                return file.text(target);
            }
            return null;
        }

        /**
         * Whether a field, a property of the constructor or a variable holds a collection of JavaScript, by how it is
         * declared: an array or a Map or a Set by its type, or an array literal or such a collection created as it
         * starts. Only of such a one does a method like push or set change state: an injected Java object has methods
         * of those names too.
         */
        private boolean holdsCollection(int declaration) {
            int typeNode = file.child(declaration, "type");
            if (typeNode != 0) {
                String text = file.sourceText(typeNode).strip();
                return text.endsWith("[]") || COLLECTION_TYPE.matcher(text).matches();
            }
            int initializer = file.child(declaration, "initializer");
            if (file.is(initializer, "ArrayLiteralExpression")) {
                return true;
            }
            if (file.is(initializer, "NewExpression")) {
                int created = file.child(initializer, "expression");
                return file.is(created, "Identifier") && COLLECTIONS.contains(file.text(created));
            }
            return false;
        }

        // this, or the class by its name, through which a static field is assigned
        private boolean isSelf(int expression) {
            return file.is(expression, "ThisKeyword") || file.is(expression, "Identifier") && currentClass != null && currentClass.equals(file.text(expression));
        }

        /** The names a function declares: its parameters, and the variables anywhere in its body. */
        private void declaredNames(int node, Set<String> names, boolean top) {
            if (file.is(node, "Parameter") || file.is(node, "VariableDeclaration")) {
                int name = file.child(node, "name");
                String text = file.is(name, "Identifier") ? file.text(name) : null;
                if (text != null) {
                    names.add(text);
                }
            }
            if (!top && FUNCTIONS.contains(file.kindName(node))) {
                // what a nested function declares is hidden only inside it
                return;
            }
            for (int child : file.children(node)) {
                declaredNames(child, names, false);
            }
        }

        private Method method(int member, String name, boolean inInterface) {
            List<Parameter> parameters = new ArrayList<>();
            for (int parameter : file.list(member, "parameters")) {
                int parameterName = file.child(parameter, "name");
                String text = file.is(parameterName, "Identifier") ? file.text(parameterName) : null;
                int typeNode = file.child(parameter, "type");
                TypeReference type = typeNode == 0 ? TypeReference.OBJECT : type(typeNode);
                if (file.child(parameter, "questionToken") != 0) {
                    type = type.asNullable();
                }
                parameters.add(new Parameter(text != null ? text : "arg" + parameters.size(), type, annotations(parameter), file.child(parameter, "dotDotDotToken") != 0));
            }
            int returnNode = file.child(member, "type");
            boolean isConstructor = name.equals("constructor");
            TypeReference returnType = returnNode != 0 ? type(returnNode) : isConstructor ? TypeReference.VOID : TypeReference.OBJECT;
            // a method whose body only says that the framework provides it is abstract to Java, like one TypeScript
            // was told to accept a decorator on
            boolean isAbstract = inInterface || has(member, "AbstractKeyword") || isProvided(member);
            return new Method(name, has(member, "StaticKeyword"), isAbstract, typeParameters(member), parameters, returnType, annotations(member))
                .withThrown(thrown(member));
        }

        // The Java exceptions the documentation comment of a method says it throws: @throws {IOException}, or as
        // TSDoc writes it, @throws IOException. A simple name is a type the file imports from Java, a type only
        // included; any other name is taken as qualified where it has a dot, and is no Java exception otherwise.
        private List<String> thrown(int member) {
            List<String> thrown = new ArrayList<>();
            for (int child : file.children(member)) {
                if (!file.is(child, "JSDoc")) {
                    continue;
                }
                java.util.regex.Matcher tag = THROWS_TAG.matcher(TypeScriptDocumentation.clean(file.sourceText(child)));
                while (tag.find()) {
                    String name = tag.group(1) != null ? tag.group(1) : tag.group(2);
                    String imported = javaNames().get(name);
                    String qualified = imported != null ? imported : name.contains(".") ? name : null;
                    if (qualified != null && !thrown.contains(qualified)) {
                        thrown.add(qualified);
                    }
                }
            }
            return thrown;
        }

        // The qualified name of every type the file imports from Java, by the name the file gives it, with those
        // imported as a type only, which is how a type named in a comment alone is imported
        private Map<String, String> javaNames() {
            Map<String, String> names = javaNames;
            if (names == null) {
                names = new HashMap<>();
                for (int statement : file.list(file.root(), "statements")) {
                    String specifier = file.is(statement, "ImportDeclaration") ? file.text(file.child(statement, "moduleSpecifier")) : null;
                    int clause = file.child(statement, "importClause");
                    if (specifier == null || !specifier.startsWith(JAVA_SCHEME) || clause == 0) {
                        continue;
                    }
                    for (int element : file.list(file.child(clause, "namedBindings"), "elements")) {
                        int imported = file.child(element, "propertyName");
                        String importedName = file.text(imported != 0 ? imported : file.child(element, "name"));
                        String localName = file.text(file.child(element, "name"));
                        if (importedName != null && localName != null) {
                            names.put(localName, specifier.substring(JAVA_SCHEME.length()) + "." + importedName);
                        }
                    }
                }
                javaNames = names;
            }
            return names;
        }

        // Whether the body of a method is one call of the helper that says the framework provides the method
        private boolean isProvided(int member) {
            int body = file.child(member, "body");
            String helper = providedHelper();
            if (body == 0 || helper == null) {
                return false;
            }
            List<Integer> statements = file.list(body, "statements");
            if (statements.size() != 1 || !(file.is(statements.get(0), "ReturnStatement") || file.is(statements.get(0), "ExpressionStatement"))) {
                return false;
            }
            int call = file.child(statements.get(0), "expression");
            int callee = file.is(call, "CallExpression") ? file.child(call, "expression") : 0;
            return file.is(callee, "Identifier") && helper.equals(file.text(callee)) && file.list(call, "arguments").isEmpty();
        }

        // The name the file imports the helper by, or null if it does not import it
        private @Nullable String providedHelper() {
            for (int statement : file.list(file.root(), "statements")) {
                if (!file.is(statement, "ImportDeclaration") || !HELPER_MODULE_NAME.equals(file.text(file.child(statement, "moduleSpecifier")))) {
                    continue;
                }
                for (int element : file.list(file.child(file.child(statement, "importClause"), "namedBindings"), "elements")) {
                    int imported = file.child(element, "propertyName");
                    if (PROVIDED_FUNCTION.equals(file.text(imported != 0 ? imported : file.child(element, "name")))) {
                        return file.text(file.child(element, "name"));
                    }
                }
            }
            return null;
        }

        private boolean has(int declaration, String modifierKind) {
            for (int modifier : file.list(declaration, "modifiers")) {
                if (file.is(modifier, modifierKind)) {
                    return true;
                }
            }
            return false;
        }

        private List<TypeParameter> typeParameters(int declaration) {
            List<TypeParameter> parameters = new ArrayList<>();
            for (int parameter : file.list(declaration, "typeParameters")) {
                String name = file.text(file.child(parameter, "name"));
                int constraint = file.child(parameter, "constraint");
                if (name != null) {
                    parameters.add(new TypeParameter(name, constraint == 0 ? null : type(constraint)));
                }
            }
            return parameters;
        }

        private List<Annotation> annotations(int declaration) {
            List<Annotation> annotations = new ArrayList<>();
            for (int modifier : file.list(declaration, "modifiers")) {
                if (!file.is(modifier, "Decorator")) {
                    continue;
                }
                int expression = file.child(modifier, "expression");
                Annotation annotation = annotation(expression);
                if (annotation != null) {
                    annotations.add(annotation);
                } else {
                    refuseBoundAnnotation(expression);
                }
            }
            return annotations;
        }

        // A constant that holds an annotation called with its members, const MAIN = Named("main"), runs as a decorator and
        // says nothing to the build, which reads annotations where they are written
        private void refuseBoundAnnotation(int expression) {
            String name = file.is(expression, "Identifier") ? file.text(expression) : null;
            if (name == null) {
                return;
            }
            for (int statement : file.list(file.root(), "statements")) {
                for (int declaration : file.is(statement, "VariableStatement") ? file.list(file.child(statement, "declarationList"), "declarations") : List.<Integer>of()) {
                    int initializer = file.child(declaration, "initializer");
                    String called = file.is(initializer, "CallExpression") ? file.text(file.child(initializer, "expression")) : null;
                    Resolved callee = name.equals(file.text(file.child(declaration, "name"))) && called != null ? typeWithoutValue(called) : null;
                    if (callee != null && annotationName(callee.qualifiedName()) != null) {
                        throw new TypeScriptCompilationException(List.of(file.fileName() + ": the decorator @" + name + " is an annotation that is bound to a name, which the build does "
                            + "not read. Write the annotation where it applies: @" + file.sourceText(initializer).strip()));
                    }
                }
            }
        }

        /** The annotation an expression applies: its name alone, or a call with its members. Null for any other decorator. */
        private @Nullable Annotation annotation(int expression) {
            boolean called = file.is(expression, "CallExpression");
            Resolved callee = resolved(called ? file.child(expression, "expression") : expression);
            String name = callee == null ? null : annotationName(callee.qualifiedName());
            if (name == null) {
                // a decorator of the application itself: it runs, and says nothing to the build
                return null;
            }
            Map<String, Object> members = new LinkedHashMap<>();
            if (called) {
                List<Integer> arguments = file.list(expression, "arguments");
                if (arguments.size() == 1 && file.is(arguments.get(0), "ObjectLiteralExpression")) {
                    for (int property : file.list(arguments.get(0), "properties")) {
                        String member = file.is(property, "PropertyAssignment") ? file.text(file.child(property, "name")) : null;
                        if (member != null) {
                            members.put(member, value(file.child(property, "initializer")));
                        }
                    }
                } else if (!arguments.isEmpty()) {
                    members.put("value", value(arguments.get(0)));
                }
            }
            return new Annotation(name, members);
        }

        /** The Java annotation type a name refers to: one of the class path, or one the sources declare. */
        private @Nullable String annotationName(String qualified) {
            if (qualified.startsWith(JAVA_MODULE)) {
                return javaName(qualified);
            }
            String declared;
            if (qualified.startsWith("\"")) {
                int end = qualified.lastIndexOf("\".");
                String declaringPackage = packageOf(qualified.substring(1, end));
                declared = (declaringPackage.isEmpty() ? "" : declaringPackage + ".") + qualified.substring(end + 2);
            } else {
                declared = qualify(qualified);
            }
            return declaredAnnotations.contains(declared) ? declared : null;
        }

        /**
         * Reads the declaration of an annotation. {@code annotation<Members>(Stereotype, ...)} declares the members by
         * its type argument and the annotations of the annotation by its arguments; a member that may be left out has
         * an empty default. {@code annotation(MembersClass)} hands both to a class, which can also say what a member
         * defaults to and is annotated with.
         */
        private Type annotationType(String name, int call) {
            Integer membersClass = memberClasses.get(name);
            if (membersClass != null) {
                return annotationType(name, membersClass, annotations(membersClass));
            }
            List<Annotation> stereotypes = new ArrayList<>();
            for (int argument : file.list(call, "arguments")) {
                Annotation stereotype = annotation(argument);
                if (stereotype == null) {
                    throw new TypeScriptCompilationException(List.of(file.fileName() + ": the annotation " + name
                        + " is declared by the annotations it carries, or by one class of the same file: " + file.sourceText(argument).strip()));
                }
                stereotypes.add(stereotype);
            }
            List<Method> members = new ArrayList<>();
            Map<String, Object> defaults = new LinkedHashMap<>();
            List<Integer> typeArguments = file.list(call, "typeArguments");
            for (int signature : typeArguments.isEmpty() ? List.<Integer>of() : memberSignatures(typeArguments.get(0))) {
                String member = file.is(signature, "PropertySignature") ? file.text(file.child(signature, "name")) : null;
                if (member == null) {
                    continue;
                }
                int declaredType = file.child(signature, "type");
                TypeReference type = declaredType == 0 ? TypeReference.of("java.lang.String") : type(declaredType);
                if (file.child(signature, "postfixToken") != 0) {
                    // a member that may be left out has a default in Java
                    Object empty = emptyValue(type);
                    if (empty == null) {
                        throw new TypeScriptCompilationException(List.of(file.fileName() + ": the optional member " + member
                            + " of the annotation " + name + " needs a default, which a class that declares the annotation can give"));
                    }
                    defaults.put(member, empty);
                }
                members.add(new Method(member, false, true, List.of(), List.of(), type, List.of()));
            }
            return new Type(packageName, name, TypeKind.ANNOTATION, List.of(), null, List.of(), stereotypes, null, members, List.of(), defaults, null, List.of());
        }

        /**
         * Reads the declaration of a Java interface that is a value, as a validation group is: an interface without
         * methods that extends the interfaces it is given, and which the constant is where Java takes a class.
         */
        private Type javaInterfaceType(String name, int call) {
            List<TypeReference> extended = new ArrayList<>();
            for (int argument : file.list(call, "arguments")) {
                TypeReference reference = file.is(argument, "Identifier") || file.is(argument, "PropertyAccessExpression")
                    ? named(argument, List.of()) : null;
                if (reference == null) {
                    throw new TypeScriptCompilationException(List.of(file.fileName() + ": the interface " + name
                        + " extends interfaces, which are named: " + file.sourceText(argument).strip()));
                }
                extended.add(reference);
            }
            mark(name, file.child(file.parent(call), "name"));
            return new Type(packageName, name, TypeKind.INTERFACE, List.of(), null, extended, List.of(), null, List.of(), List.of(), Map.of(), name, List.of());
        }

        /**
         * Reads the class form: the properties of the class are the members, an initializer is the default of a
         * member, and the decorators of a property are the annotations of the member.
         */
        private Type annotationType(String name, Integer membersClass, List<Annotation> stereotypes) {
            List<Method> members = new ArrayList<>();
            Map<String, Object> defaults = new LinkedHashMap<>();
            for (int property : file.list(membersClass, "members")) {
                String member = file.is(property, "PropertyDeclaration") ? file.text(file.child(property, "name")) : null;
                if (member == null) {
                    throw new TypeScriptCompilationException(List.of(file.fileName() + ": the class that declares the annotation " + name
                        + " can only have properties: " + file.sourceText(property).strip()));
                }
                int initializer = file.child(property, "initializer");
                Object defaultValue = initializer == 0 ? null : value(initializer);
                int declaredType = file.child(property, "type");
                TypeReference type = declaredType != 0 ? type(declaredType) : literalType(defaultValue);
                if (defaultValue == null && file.is(file.child(property, "postfixToken"), "QuestionToken")) {
                    defaultValue = emptyValue(type);
                    if (defaultValue == null) {
                        throw new TypeScriptCompilationException(List.of(file.fileName() + ": the optional member " + member
                            + " of the annotation " + name + " needs a default"));
                    }
                }
                if (defaultValue != null) {
                    defaults.put(member, defaultValue);
                }
                members.add(new Method(member, false, true, List.of(), List.of(), type, annotations(property)));
            }
            return new Type(packageName, name, TypeKind.ANNOTATION, List.of(), null, List.of(), stereotypes, null, members, List.of(), defaults, null, List.of());
        }

        private static TypeReference literalType(@Nullable Object value) {
            return TypeReference.of(value instanceof Boolean ? "boolean" : value instanceof Number ? "double" : "java.lang.String");
        }

        /** The members of a type literal, or of an interface of this file that a type names. */
        private List<Integer> memberSignatures(int typeNode) {
            if (file.is(typeNode, "TypeLiteral")) {
                return file.list(typeNode, "members");
            }
            if (file.is(typeNode, "TypeReference")) {
                String name = file.text(file.child(typeNode, "typeName"));
                for (int statement : file.list(file.root(), "statements")) {
                    if (file.is(statement, "InterfaceDeclaration") && name != null && name.equals(file.text(file.child(statement, "name")))) {
                        return file.list(statement, "members");
                    }
                }
            }
            throw new TypeScriptCompilationException(List.of(file.fileName() + ": the members of an annotation are declared by a type literal"
                + " or an interface of the same file: " + file.sourceText(typeNode).strip()));
        }

        private static @Nullable Object emptyValue(TypeReference type) {
            return switch (type.name()) {
                case "java.lang.String" -> "";
                case "int", "long", "double" -> 0L;
                case "boolean" -> false;
                case "java.util.List" -> List.of();
                default -> null;
            };
        }

        private Object value(int node) {
            if (file.is(node, "CallExpression")) {
                // another annotation with its members, as a member of Java takes one
                Annotation nested = annotation(node);
                if (nested != null) {
                    return nested;
                }
            }
            switch (file.kindName(node)) {
                case "StringLiteral", "NoSubstitutionTemplateLiteral" -> {
                    return String.valueOf(file.text(node));
                }
                case "NumericLiteral" -> {
                    return number(String.valueOf(file.text(node)));
                }
                case "TrueKeyword" -> {
                    return true;
                }
                case "FalseKeyword" -> {
                    return false;
                }
                case "PrefixUnaryExpression" -> {
                    Object operand = value(file.child(node, "operand"));
                    if (operand instanceof Long integer) {
                        return -integer;
                    }
                    if (operand instanceof Double fraction) {
                        return -fraction;
                    }
                }
                case "ArrayLiteralExpression" -> {
                    List<Object> elements = new ArrayList<>();
                    for (int element : file.list(node, "elements")) {
                        elements.add(value(element));
                    }
                    return elements;
                }
                case "PropertyAccessExpression" -> {
                    // a constant of a TypeScript class is its value. A member of an enum has a value too, and is
                    // the constant of the Java enum: what the annotation takes is decided where its type is known.
                    Resolved owner = resolved(file.child(node, "expression"));
                    Object literal = owner == null || (owner.flags() & SYMBOL_ENUM) != 0 ? null : literals.get(file.handle(file.child(node, "name")));
                    if (literal != null) {
                        return literal instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue()) ? (Object) number.longValue() : literal;
                    }
                    // a class that another declares, as MethodOrderer.OrderAnnotation, or an annotation of Java that
                    // one declares, as Mapper.Mapping, which is a function
                    Resolved declared = resolved(node);
                    if (declared != null && ((declared.flags() & SYMBOL_CLASS) != 0
                        || declared.qualifiedName().startsWith(JAVA_MODULE) && (declared.flags() & SYMBOL_JAVA_TYPE) != 0)) {
                        String nested = typeName(node);
                        if (nested != null) {
                            return new ClassValue(nested);
                        }
                    }
                    // a constant of an enum, or of a Java type
                    String type = typeName(file.child(node, "expression"));
                    String constant = file.text(file.child(node, "name"));
                    if (type != null && constant != null) {
                        // a member of an enum of the sources is the constant of Java that is named after it
                        String named = owner != null && (owner.flags() & SYMBOL_ENUM) != 0 && !owner.qualifiedName().startsWith(JAVA_MODULE) ? constantName(constant) : null;
                        return new EnumValue(type, named == null ? constant : named);
                    }
                }
                case "Identifier" -> {
                    Object literal = literals.get(file.handle(node));
                    if (literal != null) {
                        return literal instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue()) ? (Object) number.longValue() : literal;
                    }
                    String type = typeName(node);
                    if (type != null) {
                        return new ClassValue(type);
                    }
                }
                default -> {
                    // falls through to the failure below
                }
            }
            throw new TypeScriptCompilationException(List.of(file.fileName() + ": the value of an annotation member has to be a constant, a class or a list of those: "
                + file.sourceText(node).strip()));
        }

        private static Object number(String text) {
            return text.contains(".") || text.contains("e") || text.contains("E") ? (Object) Double.parseDouble(text) : (Object) Long.parseLong(text);
        }

        private @Nullable Resolved resolved(int node) {
            if (file.is(node, "QualifiedName")) {
                return resolved(file.child(node, "right"));
            }
            if (file.is(node, "PropertyAccessExpression")) {
                // a type that another declares, as Mapper.Mapping: the checker resolves it at its last name
                return resolved(file.child(node, "name"));
            }
            Integer index = file.is(node, "Identifier") ? lookups.get(file.handle(node)) : null;
            Resolved found = index == null ? null : resolved.get(index);
            return found != null || !file.is(node, "Identifier") ? found : typeWithoutValue(String.valueOf(file.text(node)));
        }

        // The interface a name refers to where it is no value, as in a decorator: the checker resolves it where the
        // file imports or declares it
        private @Nullable Resolved typeWithoutValue(String name) {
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

        /** The name of the Java type an identifier refers to, or null if it does not refer to a type. */
        private @Nullable String typeName(int identifier) {
            TypeReference reference = named(identifier, List.of());
            return reference == null || reference.typeVariable() ? null : reference.name();
        }

        /** The Java type a name refers to with the given type arguments, or null if the name is not that of a type. */
        private @Nullable TypeReference named(int identifier, List<Integer> typeArguments) {
            Resolved name = resolved(identifier);
            if (name == null) {
                return null;
            }
            String qualified = name.qualifiedName();
            if ((name.flags() & SYMBOL_TYPE_PARAMETER) != 0) {
                // the checker qualifies a type parameter with the type that declares it
                return new TypeReference(qualified.substring(qualified.lastIndexOf('.') + 1), List.of(), true, false);
            }
            List<TypeReference> arguments = new ArrayList<>();
            for (int argument : typeArguments) {
                arguments.add(type(argument));
            }
            String java;
            if (qualified.startsWith(JAVA_MODULE)) {
                java = javaName(qualified);
                // Beside a Java interface with default methods the declarations have a type with only the methods
                // a class has to write. A class that implements it implements the interface. It is Required$ where the
                // interface has a nested Java type named Required, which the declarations declare as a class (BL8)
                if (java.endsWith(REQUIRED_RENAMED_SUFFIX)) {
                    java = java.substring(0, java.length() - REQUIRED_RENAMED_SUFFIX.length());
                } else if (java.endsWith(REQUIRED_SUFFIX) && (name.flags() & (SYMBOL_JAVA_TYPE | SYMBOL_ENUM)) == 0) {
                    java = java.substring(0, java.length() - REQUIRED_SUFFIX.length());
                }
            } else if (qualified.startsWith(HELPER_MODULE)) {
                java = HELPER_TYPES.get(qualified.substring(HELPER_MODULE.length()));
            } else if (qualified.startsWith("\"")) {
                // a type of the application, exported by the module of another file or of this one
                int end = qualified.lastIndexOf("\".");
                String typePackage = packageOf(qualified.substring(1, end));
                java = (typePackage.isEmpty() ? "" : typePackage + ".") + qualified.substring(end + 2);
                TypeReference aliased = aliased(java, arguments);
                if (aliased != null) {
                    return aliased;
                }
            } else if (localTypes.contains(qualified)) {
                java = (packageName.isEmpty() ? "" : packageName + ".") + qualified;
            } else if (ASYNC_ITERABLES.contains(qualified)) {
                // what an async generator returns: Java subscribes to it. Only the type of an item has a meaning there
                return TypeReference.of("org.reactivestreams.Publisher", arguments.isEmpty() ? TypeReference.OBJECT : arguments.get(0));
            } else if (qualified.equals("Record")) {
                return TypeReference.of("java.util.Map", TypeReference.of("java.lang.String"), arguments.size() > 1 ? arguments.get(1) : TypeReference.OBJECT);
            } else {
                // an alias the module keeps to itself
                TypeReference aliased = aliased(qualify(qualified), arguments);
                if (aliased != null) {
                    return aliased;
                }
                java = GLOBAL_TYPES.get(qualified);
            }
            return java == null ? null : new TypeReference(java, arguments, false, false, KEYED_TYPES.contains(qualified));
        }

        private TypeReference type(int node) {
            switch (file.kindName(node)) {
                case "StringKeyword", "TemplateLiteralType" -> {
                    return TypeReference.of("java.lang.String");
                }
                case "NumberKeyword" -> {
                    return TypeReference.of("double");
                }
                case "BooleanKeyword" -> {
                    return TypeReference.of("boolean");
                }
                case "VoidKeyword" -> {
                    return TypeReference.VOID;
                }
                case "BigIntKeyword" -> {
                    return TypeReference.BIGINT;
                }
                case "ArrayType" -> {
                    return TypeReference.of("java.util.List", type(file.child(node, "elementType")));
                }
                case "TypeOperator" -> {
                    // what is read only is the type it is read as. The others, as keyof, name no type of Java
                    return file.sourceText(node).strip().startsWith("readonly") ? type(file.child(node, "type")) : TypeReference.OBJECT;
                }
                case "ParenthesizedType" -> {
                    return type(file.child(node, "type"));
                }
                case "TypeLiteral" -> {
                    return inlineShape(node);
                }
                case "TypeReference" -> {
                    TypeReference reference = named(file.child(node, "typeName"), file.list(node, "typeArguments"));
                    return reference != null ? reference : TypeReference.OBJECT;
                }
                case "TypeQuery" -> {
                    // the type of the constant that declares an annotation is to Java the annotation type
                    Resolved constant = resolved(file.child(node, "exprName"));
                    String annotation = constant == null ? null : annotationName(constant.qualifiedName());
                    return annotation != null ? TypeReference.of(annotation) : TypeReference.OBJECT;
                }
                case "ImportType" -> {
                    // the type a module exports, named without importing it: how the compiler writes a type it
                    // inferred that the source has no name for
                    int qualifier = file.child(node, "qualifier");
                    TypeReference reference = qualifier == 0 ? null : named(qualifier, file.list(node, "typeArguments"));
                    return reference != null ? reference : TypeReference.OBJECT;
                }
                case "LiteralType" -> {
                    // a type that is one value is to Java the type of that value
                    return switch (file.kindName(file.child(node, "literal"))) {
                        case "StringLiteral", "NoSubstitutionTemplateLiteral" -> TypeReference.of("java.lang.String");
                        case "NumericLiteral", "PrefixUnaryExpression" -> TypeReference.of("double");
                        case "TrueKeyword", "FalseKeyword" -> TypeReference.of("boolean");
                        default -> TypeReference.OBJECT;
                    };
                }
                case "UnionType" -> {
                    // T | null and T | undefined are a nullable T. A union of types that are one type to Java, as
                    // one of string literals is, is that type. Any other union is beyond what Java can say.
                    TypeReference only = null;
                    boolean same = true;
                    boolean nullable = false;
                    for (int member : file.list(node, "types")) {
                        if (isNull(member)) {
                            nullable = true;
                        } else {
                            TypeReference written = type(member);
                            same &= only == null || only.equals(written);
                            only = written;
                        }
                    }
                    TypeReference union = same && only != null ? only : TypeReference.OBJECT;
                    return nullable ? union.asNullable() : union;
                }
                default -> {
                    return TypeReference.OBJECT;
                }
            }
        }

        private boolean isNull(int typeNode) {
            if (file.is(typeNode, "UndefinedKeyword") || file.is(typeNode, "NullKeyword")) {
                return true;
            }
            return file.is(typeNode, "LiteralType") && file.is(file.child(typeNode, "literal"), "NullKeyword");
        }

        private static String javaName(String qualified) {
            // "java:jakarta.inject".Singleton is jakarta.inject.Singleton
            int end = qualified.indexOf('"', JAVA_MODULE.length());
            return qualified.substring(JAVA_MODULE.length(), end) + qualified.substring(end + 1);
        }
    }
}
