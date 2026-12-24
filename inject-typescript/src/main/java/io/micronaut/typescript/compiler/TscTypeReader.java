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
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import io.micronaut.typescript.typings.JavaApiTypings;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves TypeScript AST type nodes, type aliases, generics, union types, and inline object shapes
 * into {@link TypeReference} instances for {@link TypeScriptModelExtractor}.
 */
@Internal
final class TscTypeReader {

    static final String THROWABLE = "java.lang.Throwable";
    // the Java class the generated type of a TypeScript class that extends Error extends
    static final String JS_ERROR = "io.micronaut.context.typescript.JsError";

    private static final String JAVA_CLASS = "java.lang.Class";
    private static final String JAVA_LIST = "java.util.List";
    private static final String JAVA_SET = "java.util.Set";
    private static final String JAVA_MAP = "java.util.Map";
    private static final String PUBLISHER = "org.reactivestreams.Publisher";
    private static final String JAVA_STRING = "java.lang.String";
    private static final String DOUBLE = "double";
    private static final String BOOLEAN = "boolean";
    private static final String MEMBERS = "members";
    private static final String TYPE_PARAMETERS = "typeParameters";
    private static final String LITERAL = "literal";
    private static final String TYPE_ALIAS_DECLARATION = "TypeAliasDeclaration";
    private static final String INTERSECTION_TYPE = "IntersectionType";
    private static final String TYPE_LITERAL = "TypeLiteral";
    private static final String LITERAL_TYPE = "LiteralType";
    private static final String STRING_LITERAL = "StringLiteral";
    private static final String NO_SUBSTITUTION_TEMPLATE_LITERAL = "NoSubstitutionTemplateLiteral";
    private static final String PROPERTY_SIGNATURE = "PropertySignature";

    private static final String REQUIRED_SUFFIX = "." + JavaApiTypings.REQUIRED;
    private static final String REQUIRED_RENAMED_SUFFIX = "." + JavaApiTypings.REQUIRED_RENAMED;

    private static final String ANNOTATION_OF = "AnnotationOf";

    /** The types of the helper module, as the Java types they stand for. */
    private static final Map<String, String> HELPER_TYPES = Map.ofEntries(
        Map.entry("int", "int"),
        Map.entry("long", "long"),
        Map.entry("bytes", "byte[]"),
        Map.entry("JavaClass", JAVA_CLASS),
        Map.entry("JavaClassOf", JAVA_CLASS),
        Map.entry("JavaClassLiteral", JAVA_CLASS),
        Map.entry("JavaIterable", "java.lang.Iterable"),
        Map.entry("JavaCollection", "java.util.Collection"),
        Map.entry("JavaList", JAVA_LIST),
        Map.entry("JavaSet", JAVA_SET),
        Map.entry("JavaMap", JAVA_MAP),
        Map.entry("JavaOptional", "java.util.Optional"),
        Map.entry("JavaFuture", "java.util.concurrent.CompletionStage"),
        Map.entry("JavaPublisher", PUBLISHER)
    );

    /** The types TypeScript and JavaScript define themselves, as the Java types they stand for. */
    private static final Set<String> ASYNC_ITERABLES = Set.of("AsyncGenerator", "AsyncIterable", "AsyncIterableIterator");
    // the types of JavaScript that Java has the same type for as for another: a map with keys of any type, which is not an
    // object used as one, a set, and an array, which is not a list of Java
    private static final Set<String> KEYED_TYPES = Set.of("Map", "ReadonlyMap", "Set", "ReadonlySet", "Array", "ReadonlyArray");
    private static final Map<String, String> GLOBAL_TYPES = Map.ofEntries(
        Map.entry("Array", JAVA_LIST),
        Map.entry("ReadonlyArray", JAVA_LIST),
        Map.entry("Map", JAVA_MAP),
        Map.entry("ReadonlyMap", JAVA_MAP),
        Map.entry("Set", JAVA_SET),
        Map.entry("ReadonlySet", JAVA_SET),
        Map.entry("Promise", "java.util.concurrent.CompletionStage"),
        Map.entry("Date", "java.time.Instant"),
        Map.entry("String", JAVA_STRING),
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

    private final TscSymbolResolver symbols;
    private final Set<String> declaredAnnotations;
    // The types the sources declare at the top of a module, which are the ones the build knows
    private final Set<Declaration> declared = new HashSet<>();
    // The aliases the sources declare for a type that is no object type
    private final Map<Declaration, Alias> aliases = new HashMap<>();
    private final Set<Declaration> expanding = new HashSet<>();

    TscTypeReader(TscSymbolResolver symbols, Set<String> declaredAnnotations) {
        this.symbols = symbols;
        this.declaredAnnotations = declaredAnnotations;
    }

    /**
     * Notes that a source declares a type the build knows.
     *
     * @param file The source, as the compiler names it
     * @param name The qualified name of the Java type that stands for it
     */
    void declare(String file, String name) {
        declared.add(new Declaration(file, name));
    }

    // An alias of an object type is a shape, which has a Java type. Any other alias is another way to write a
    // type, and stands for that type where a signature names it. An object type that it writes inside that one, as in
    // { id: string }[], has no name in Java, and is any object there.
    void findAliases(FileScope scope) {
        TscSourceFile file = scope.file();
        for (int statement : file.list(file.root(), "statements")) {
            String name = file.is(statement, TYPE_ALIAS_DECLARATION) ? file.text(file.child(statement, "name")) : null;
            if (name != null && !isShapeAlias(file, statement) && stringUnion(file, statement) == null) {
                aliases.put(new Declaration(file.fileName(), scope.qualify(name)), new Alias(scope, statement));
            }
        }
    }

    /**
     * The values of an alias of a union of string literals, by the names of the constants that stand for them.
     * Such an alias is an enum to Java, as an enum with those values is. A value has the name Java would give a
     * constant: {@code loose-fit} is {@code LOOSE_FIT}. Null for any other declaration, and for a union whose
     * values have no names of their own, which is a string to Java.
     */
    @Nullable Map<String, Object> stringUnion(TscSourceFile file, int declaration) {
        if (!file.is(declaration, TYPE_ALIAS_DECLARATION) || !file.list(declaration, TYPE_PARAMETERS).isEmpty()) {
            return null;
        }
        int union = file.child(declaration, "type");
        if (!file.is(union, "UnionType")) {
            return null;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (int member : file.list(union, "types")) {
            int literal = file.is(member, LITERAL_TYPE) ? file.child(member, LITERAL) : 0;
            String value = literal != 0 && (file.is(literal, STRING_LITERAL) || file.is(literal, NO_SUBSTITUTION_TEMPLATE_LITERAL)) ? file.text(literal) : null;
            String constant = value == null ? null : TypeScriptModelExtractor.constantName(value);
            if (constant == null || values.putIfAbsent(constant, value) != null) {
                return null;
            }
        }
        return values.size() < 2 ? null : values;
    }

    // An object type that has an index signature and nothing else, an object used as a map
    boolean isDictionary(TscSourceFile file, int node) {
        List<Integer> members = file.is(node, TYPE_LITERAL) ? file.list(node, MEMBERS) : List.of();
        return members.size() == 1 && file.is(members.get(0), "IndexSignature");
    }

    /**
     * @param file The source
     * @param declaration A declaration of it
     * @return Whether it is an alias of an object type, which is a shape with a name, as an interface is
     */
    boolean isShapeAlias(TscSourceFile file, int declaration) {
        int type = file.is(declaration, TYPE_ALIAS_DECLARATION) ? file.child(declaration, "type") : 0;
        return file.is(type, TYPE_LITERAL) && !isDictionary(file, type);
    }

    /** The type an alias stands for with the given type arguments, or null if the name is that of no alias. */
    private @Nullable TypeReference aliased(Declaration declaration, List<TypeReference> arguments) {
        Alias alias = aliases.get(declaration);
        if (alias == null) {
            return null;
        }
        if (!expanding.add(declaration)) {
            // an alias that names itself
            return TypeReference.OBJECT;
        }
        try {
            return substituted(type(alias.scope(), alias.type()), bound(alias, arguments));
        } finally {
            expanding.remove(declaration);
        }
    }

    // What the type parameters of an alias stand for
    private static Map<String, TypeReference> bound(Alias alias, List<TypeReference> arguments) {
        TscSourceFile file = alias.scope().file();
        Map<String, TypeReference> bound = new HashMap<>();
        List<Integer> parameters = file.list(alias.declaration(), TYPE_PARAMETERS);
        for (int i = 0; i < parameters.size(); i++) {
            String parameter = file.text(file.child(parameters.get(i), "name"));
            if (parameter != null) {
                bound.put(JavaNames.typeVariable(parameter), i < arguments.size() ? arguments.get(i) : TypeReference.OBJECT);
            }
        }
        return bound;
    }

    /**
     * The types that are extended or implemented by a name. They are more than one where the name is that of an alias
     * of an intersection, which joins the overloads of Java interfaces that TypeScript does not let an interface
     * extend one beside the other.
     *
     * @param scope The scope of the source
     * @param identifier The name
     * @param typeArguments The type arguments it is given
     * @return The types, without those that are none to Java
     */
    List<TypeReference> supertypes(FileScope scope, int identifier, List<Integer> typeArguments) {
        TscSymbolResolver.Resolved name = symbols.resolved(scope.file(), identifier);
        Declaration declaration = name == null || name.origin() != TscSymbolResolver.Origin.APPLICATION ? null
            : new Declaration(String.valueOf(name.file()), name.name());
        Alias alias = declaration == null ? null : aliases.get(declaration);
        if (alias == null || !alias.scope().file().is(alias.type(), INTERSECTION_TYPE)) {
            TypeReference reference = named(scope, identifier, typeArguments);
            return reference == null ? List.of() : List.of(reference);
        }
        if (!expanding.add(declaration)) {
            return List.of();
        }
        try {
            Map<String, TypeReference> bound = bound(alias, typeArguments.stream().map(argument -> type(scope, argument)).toList());
            TscSourceFile file = alias.scope().file();
            List<TypeReference> supertypes = new ArrayList<>();
            for (int part : file.list(alias.type(), "types")) {
                if (file.is(part, "TypeReference")) {
                    supertypes(alias.scope(), file.child(part, "typeName"), file.list(part, "typeArguments"))
                        .forEach(supertype -> supertypes.add(substituted(supertype, bound)));
                }
            }
            return supertypes;
        } finally {
            expanding.remove(declaration);
        }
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
        return type.withArguments(arguments);
    }

    // The type a field or a parameter is declared with. One declared without a type has the type of the literal it
    // starts as, and is otherwise any object: the build reads what is written, and infers nothing.
    TypeReference declaredType(FileScope scope, int declaration) {
        TscSourceFile file = scope.file();
        int typeNode = file.child(declaration, "type");
        TypeReference type;
        if (typeNode != 0) {
            type = type(scope, typeNode);
        } else {
            int initializer = file.child(declaration, "initializer");
            type = switch (initializer == 0 ? "" : file.kindName(initializer)) {
                case STRING_LITERAL, NO_SUBSTITUTION_TEMPLATE_LITERAL, "TemplateExpression" -> TypeReference.of(JAVA_STRING);
                case "NumericLiteral" -> TypeReference.of(DOUBLE);
                case "TrueKeyword", "FalseKeyword" -> TypeReference.of(BOOLEAN);
                default -> TypeReference.OBJECT;
            };
        }
        // a parameter says that it may be left out with a token of its own, a field with the one that follows its name
        boolean optional = file.child(declaration, "questionToken") != 0 || file.is(file.child(declaration, "postfixToken"), "QuestionToken");
        return optional ? type.asNullable() : type;
    }

    List<TypeParameter> typeParameters(FileScope scope, int declaration) {
        TscSourceFile file = scope.file();
        List<TypeParameter> parameters = new ArrayList<>();
        for (int parameter : file.list(declaration, TYPE_PARAMETERS)) {
            String name = file.text(file.child(parameter, "name"));
            int constraint = file.child(parameter, "constraint");
            if (name != null) {
                parameters.add(new TypeParameter(JavaNames.typeVariable(name), constraint == 0 ? null : type(scope, constraint)));
            }
        }
        return parameters;
    }

    /** The properties an interface or an object type declares. A method written as a property is one too. */
    List<Field> properties(FileScope scope, int declaration, String owner) {
        TscSourceFile file = scope.file();
        List<Field> properties = new ArrayList<>();
        for (int member : file.list(declaration, MEMBERS)) {
            int memberName = file.child(member, "name");
            String name = file.is(member, PROPERTY_SIGNATURE) && (file.is(memberName, "Identifier") || file.is(memberName, STRING_LITERAL)) ? file.text(memberName) : null;
            if (name != null) {
                TypeScriptModelExtractor.mark(file, scope.lines(), owner + "." + name, memberName);
                TscDecoratorReader.document(file, scope.documentation(), owner + "." + name, member);
                TscDecoratorReader.ShapeAnnotations added = scope.shapeAnnotations().get(owner);
                properties.add(new Field(name, declaredType(scope, member), false, hasModifier(file, member, "ReadonlyKeyword"), true, false, false,
                    added == null ? List.of() : List.copyOf(added.ofProperties().getOrDefault(name, List.of()))));
            }
        }
        return properties;
    }

    /** The name of the Java type an identifier refers to, or null if it does not refer to a type. */
    @Nullable String typeName(FileScope scope, int identifier) {
        TypeReference reference = named(scope, identifier, List.of());
        return reference == null || reference.typeVariable() ? null : reference.name();
    }

    /** The Java type a name refers to with the given type arguments, or null if the name is not that of a type. */
    @Nullable TypeReference named(FileScope scope, int identifier, List<Integer> typeArguments) {
        TscSourceFile file = scope.file();
        TscSymbolResolver.Resolved name = symbols.resolved(file, identifier);
        if (name == null) {
            return null;
        }
        String declaredName = name.name();
        if ((name.flags() & TscSymbolResolver.SYMBOL_TYPE_PARAMETER) != 0) {
            // the checker qualifies a type parameter with the type that declares it
            return new TypeReference(JavaNames.typeVariable(declaredName.substring(declaredName.lastIndexOf('.') + 1)), List.of(), true, false);
        }
        List<TypeReference> arguments = new ArrayList<>();
        for (int argument : typeArguments) {
            arguments.add(type(scope, argument));
        }
        return switch (name.origin()) {
            case JAVA -> new TypeReference(javaType(name), arguments, false, false);
            case HELPER -> {
                if (declaredName.equals(ANNOTATION_OF)) {
                    // the annotation itself, whose type is that of the constant to a declaration of TypeScript
                    yield arguments.isEmpty() ? null : arguments.get(0);
                }
                String java = HELPER_TYPES.get(declaredName);
                yield java == null ? null : new TypeReference(java, arguments, false, false);
            }
            case APPLICATION -> {
                Declaration declaration = new Declaration(String.valueOf(name.file()), declaredName);
                TypeReference aliased = aliased(declaration, arguments);
                yield aliased != null ? aliased : declared.contains(declaration) ? new TypeReference(declaredName, arguments, false, false) : null;
            }
            case GLOBAL -> global(file, declaredName, typeArguments, arguments);
            // a type of an npm package, which Java has no type for
            case OTHER -> null;
        };
    }

    // Beside a Java interface with default methods the declarations have a type with only the methods a class has to
    // write. A class that implements it implements the interface. It is Required$ where the interface has a nested Java
    // type named Required, which the declarations declare as a class
    private static String javaType(TscSymbolResolver.Resolved name) {
        String java = name.name();
        if (java.endsWith(REQUIRED_RENAMED_SUFFIX)) {
            return java.substring(0, java.length() - REQUIRED_RENAMED_SUFFIX.length());
        }
        if (java.endsWith(REQUIRED_SUFFIX) && (name.flags() & (TscSymbolResolver.SYMBOL_JAVA_TYPE | TscSymbolResolver.SYMBOL_ENUM)) == 0) {
            return java.substring(0, java.length() - REQUIRED_SUFFIX.length());
        }
        return java;
    }

    // The Java type that stands for one of JavaScript or of the web, or null if none does
    private static @Nullable TypeReference global(TscSourceFile file, String name, List<Integer> typeArguments, List<TypeReference> arguments) {
        if (ASYNC_ITERABLES.contains(name)) {
            // what an async generator returns: Java subscribes to it. Only the type of an item has a meaning there
            return TypeReference.of(PUBLISHER, arguments.isEmpty() ? TypeReference.OBJECT : arguments.get(0));
        }
        if (name.equals("ReadableStream")) {
            // a stream of the web: Java subscribes to what is read from it. One of bytes, which is what a
            // response is written from, has an array of bytes for each chunk
            boolean bytes = typeArguments.isEmpty() || Set.of("Uint8Array", "Buffer").contains(file.sourceText(typeArguments.get(0)).strip());
            return TypeReference.of(PUBLISHER, bytes ? TypeReference.of("byte[]") : arguments.get(0));
        }
        if (name.equals("Response")) {
            // the response of the Fetch standard, which the run time makes the response of the server
            return TypeReference.of("io.micronaut.http.HttpResponse", TypeReference.OBJECT);
        }
        if (name.equals("Record")) {
            return TypeReference.dictionaryOf(arguments.size() > 1 ? arguments.get(1) : TypeReference.OBJECT);
        }
        String java = GLOBAL_TYPES.get(name);
        return java == null ? null : new TypeReference(java, arguments, false, false, KEYED_TYPES.contains(name), false);
    }

    TypeReference type(FileScope scope, int node) {
        TscSourceFile file = scope.file();
        switch (file.kindName(node)) {
            case "StringKeyword", "TemplateLiteralType" -> {
                return TypeReference.of(JAVA_STRING);
            }
            case "NumberKeyword" -> {
                return TypeReference.of(DOUBLE);
            }
            case "BooleanKeyword" -> {
                return TypeReference.of(BOOLEAN);
            }
            case "VoidKeyword" -> {
                return TypeReference.VOID;
            }
            case "BigIntKeyword" -> {
                return TypeReference.BIGINT;
            }
            case "ArrayType" -> {
                return new TypeReference(JAVA_LIST, List.of(type(scope, file.child(node, "elementType"))), false, false, true, false);
            }
            case "TypeOperator" -> {
                // what is read only is the type it is read as. The others, as keyof, name no type of Java
                return file.sourceText(node).strip().startsWith("readonly") ? type(scope, file.child(node, "type")) : TypeReference.OBJECT;
            }
            case "ParenthesizedType" -> {
                return type(scope, file.child(node, "type"));
            }
            case TYPE_LITERAL -> {
                return inlineShape(scope, node);
            }
            case "TypeReference" -> {
                TypeReference reference = named(scope, file.child(node, "typeName"), file.list(node, "typeArguments"));
                return reference != null ? reference : TypeReference.OBJECT;
            }
            case "TypeQuery" -> {
                // the type of the constant that declares an annotation is to Java the annotation type
                String annotation = TscDecoratorReader.annotationName(symbols.resolved(file, file.child(node, "exprName")), declaredAnnotations);
                return annotation != null ? TypeReference.of(annotation) : TypeReference.OBJECT;
            }
            case "ImportType" -> {
                // the type a module exports, named without importing it: how the compiler writes a type it
                // inferred that the source has no name for
                int qualifier = file.child(node, "qualifier");
                TypeReference reference = qualifier == 0 ? null : named(scope, qualifier, file.list(node, "typeArguments"));
                return reference != null ? reference : TypeReference.OBJECT;
            }
            case LITERAL_TYPE -> {
                // a type that is one value is to Java the type of that value
                return switch (file.kindName(file.child(node, LITERAL))) {
                    case STRING_LITERAL, NO_SUBSTITUTION_TEMPLATE_LITERAL -> TypeReference.of(JAVA_STRING);
                    case "NumericLiteral", "PrefixUnaryExpression" -> TypeReference.of(DOUBLE);
                    case "TrueKeyword", "FalseKeyword" -> TypeReference.of(BOOLEAN);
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
                    if (isNull(file, member)) {
                        nullable = true;
                    } else {
                        TypeReference written = type(scope, member);
                        if (only != null && isSameList(only, written)) {
                            // an array or a list of Java is a list of Java
                            only = only.keyed() ? written : only;
                        } else {
                            same &= only == null || only.equals(written);
                            only = written;
                        }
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

    // Whether two types are one list to Java, be one the array of JavaScript and the other not
    private static boolean isSameList(TypeReference one, TypeReference other) {
        return one.name().equals(JAVA_LIST) && other.name().equals(JAVA_LIST) && one.arguments().equals(other.arguments());
    }

    /**
     * An object type written in place, as in {@code find(): { title: string }}, is a shape as an interface or an
     * alias is: data with the properties it declares. It has no name, so it is given one, from where it is
     * written: the type that declares it, the method, then the parameter or {@code Result} for what the method
     * returns, and the property for a type written inside another. A type with anything but properties, one
     * that names a type variable of what surrounds it, or one that an alias writes inside another type, is left to
     * be whatever the engine makes of it.
     */
    private TypeReference inlineShape(FileScope scope, int node) {
        TscSourceFile file = scope.file();
        List<Integer> members = file.list(node, MEMBERS);
        if (isDictionary(file, node)) {
            return TypeReference.dictionaryOf(type(scope, file.child(members.get(0), "type")));
        }
        if (members.isEmpty() || !expanding.isEmpty()) {
            return TypeReference.OBJECT;
        }
        for (int member : members) {
            int memberName = file.child(member, "name");
            if (!file.is(member, PROPERTY_SIGNATURE) || !(file.is(memberName, "Identifier") || file.is(memberName, STRING_LITERAL))) {
                return TypeReference.OBJECT;
            }
        }
        String name = inlineName(file, node);
        if (name == null || !SourceVersion.isIdentifier(name)) {
            return TypeReference.OBJECT;
        }
        String unique = name;
        for (int number = 2; scope.localTypes().contains(unique); number++) {
            unique = name + number;
        }
        scope.localTypes().add(unique);
        List<Field> fields = properties(scope, node, unique);
        for (Field field : fields) {
            if (mentionsTypeVariable(field.type())) {
                scope.localTypes().remove(unique);
                return TypeReference.OBJECT;
            }
        }
        TypeScriptModelExtractor.mark(file, scope.lines(), unique, node);
        scope.inlineShapes().add(new Type(scope.packageName(), unique, TypeKind.INTERFACE, List.of(), null, List.of(), List.of(), null, List.of(), List.of(), Map.of(), null, fields));
        return TypeReference.of(scope.qualify(unique));
    }

    private static boolean mentionsTypeVariable(TypeReference type) {
        return type.typeVariable() || type.arguments().stream().anyMatch(TscTypeReader::mentionsTypeVariable);
    }

    // The name of an object type written in place, from the declarations it is written inside
    private static @Nullable String inlineName(TscSourceFile file, int node) {
        StringBuilder name = new StringBuilder();
        int inner = node;
        int current = file.parent(node);
        for (int depth = 0; current > 0 && depth < 64; depth++) {
            String kind = file.kindName(current);
            switch (kind) {
                case "Parameter", PROPERTY_SIGNATURE, "PropertyDeclaration" -> name.insert(0, capitalized(file.text(file.child(current, "name"))));
                // what the schema that checks a parameter takes, which is not what the parameter is given
                case "Decorator" -> name.insert(0, "Input");
                case "MethodDeclaration", "MethodSignature" -> {
                    if (file.child(current, "type") == inner) {
                        name.insert(0, "Result");
                    }
                    name.insert(0, capitalized(file.text(file.child(current, "name"))));
                }
                case "ClassDeclaration", "InterfaceDeclaration", TYPE_ALIAS_DECLARATION -> {
                    String declaring = file.text(file.child(current, "name"));
                    return declaring == null ? null : declaring + name;
                }
                default -> {
                    // what only wraps the type: an array, a union with null, a type argument
                }
            }
            inner = current;
            current = file.parent(current);
        }
        return null;
    }

    // A name as a part of the name of a type: each word of it with a capital, without what Java has no place for in the
    // name of a type and without a dollar sign, which separates a type from the one that declares it there
    private static String capitalized(@Nullable String text) {
        StringBuilder name = new StringBuilder();
        boolean word = true;
        for (int character : text == null ? new int[0] : text.codePoints().toArray()) {
            if (character != '$' && JavaNames.isPart(character)) {
                name.appendCodePoint(word ? Character.toUpperCase(character) : character);
                word = false;
            } else {
                word = true;
            }
        }
        return name.toString();
    }

    private static boolean isNull(TscSourceFile file, int typeNode) {
        if (file.is(typeNode, "UndefinedKeyword") || file.is(typeNode, "NullKeyword")) {
            return true;
        }
        return file.is(typeNode, LITERAL_TYPE) && file.is(file.child(typeNode, LITERAL), "NullKeyword");
    }

    static boolean hasModifier(TscSourceFile file, int declaration, String modifierKind) {
        for (int modifier : file.list(declaration, "modifiers")) {
            if (file.is(modifier, modifierKind)) {
                return true;
            }
        }
        return false;
    }

    // What tells one type of the sources from another: two files of a package may each keep one of the same name
    private record Declaration(String file, String name) {
    }

    // The declaration of an alias, and the scope of the file it is written in
    private record Alias(FileScope scope, int declaration) {

        // What it is written as
        int type() {
            return scope.file().child(declaration, "type");
        }
    }

    /**
     * Per-file state shared across type, decorator, and declaration extraction.
     *
     * @param file The parsed source file
     * @param packageName The Java package of the file
     * @param localTypes The locally declared type names in the file
     * @param inlineShapes Synthesized inline object shapes discovered while reading types
     * @param shapeAnnotations Annotations attached via {@code annotated<T>(...)}
     * @param lines Source line numbers by declaration key
     * @param documentation Cleaned JSDoc comments by declaration key
     */
    record FileScope(
        TscSourceFile file,
        String packageName,
        Set<String> localTypes,
        List<Type> inlineShapes,
        Map<String, TscDecoratorReader.ShapeAnnotations> shapeAnnotations,
        Map<String, Integer> lines,
        Map<String, String> documentation
    ) {
        String qualify(String name) {
            return packageName.isEmpty() ? name : packageName + "." + name;
        }
    }
}
