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
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts decorators, annotation declarations, annotation member values, constant expressions,
 * and JSDoc / {@code @throws} / {@code @LoopLocal} metadata from TypeScript AST nodes.
 */
@Internal
final class TscDecoratorReader {

    private static final String STATEMENTS = "statements";
    private static final String INITIALIZER = "initializer";
    private static final String EXPRESSION = "expression";
    private static final String ARGUMENTS = "arguments";
    private static final String TYPE_ARGUMENTS = "typeArguments";
    private static final String ELEMENTS = "elements";
    private static final String MEMBERS = "members";
    private static final String CALL_EXPRESSION = "CallExpression";
    private static final String IDENTIFIER = "Identifier";
    private static final String INTERFACE_DECLARATION = "InterfaceDeclaration";
    private static final String JSDOC = "JSDoc";
    private static final String JAVA_STRING = "java.lang.String";
    private static final String DOUBLE = "double";
    private static final String BOOLEAN = "boolean";

    // a tag of a documentation comment that names what a method throws, in braces as JSDoc writes it or bare as TSDoc does
    private static final Pattern THROWS_TAG = Pattern.compile("(?m)^@throws\\s+(?:\\{\\s*([A-Za-z_$][\\w$.]*)\\s*}|([A-Za-z_$][\\w$.]*))");
    private static final Pattern LOOP_LOCAL_TAG = Pattern.compile("@LoopLocal\\b");

    private final TscSymbolResolver symbols;
    private final TscTypeReader types;
    private final String sourceRoot;
    private final Set<String> declaredAnnotations;

    TscDecoratorReader(TscSymbolResolver symbols, TscTypeReader types, String sourceRoot, Set<String> declaredAnnotations) {
        this.symbols = symbols;
        this.types = types;
        this.sourceRoot = sourceRoot;
        this.declaredAnnotations = declaredAnnotations;
    }

    void findAnnotationDeclarations(TscSourceFile file, String packageName, Map<String, Integer> annotationDeclarations,
                                    Map<String, Integer> interfaceDeclarations, Map<String, Integer> memberClasses) {
        for (int statement : file.list(file.root(), STATEMENTS)) {
            if (!file.is(statement, "VariableStatement")) {
                continue;
            }
            for (int declaration : file.list(file.child(statement, "declarationList"), "declarations")) {
                String name = file.text(file.child(declaration, "name"));
                int initializer = file.child(declaration, INITIALIZER);
                if (name == null || !file.is(initializer, CALL_EXPRESSION)) {
                    continue;
                }
                TscSymbolResolver.Resolved callee = symbols.resolved(file, file.child(initializer, EXPRESSION));
                if (callee != null && callee.qualifiedName().equals(TscSymbolResolver.HELPER_MODULE + TscSymbolResolver.JAVA_INTERFACE_FUNCTION)) {
                    interfaceDeclarations.put(name, initializer);
                    continue;
                }
                if (callee != null && callee.qualifiedName().equals(TscSymbolResolver.HELPER_MODULE + TscSymbolResolver.ANNOTATION_FUNCTION)) {
                    annotationDeclarations.put(name, initializer);
                    declaredAnnotations.add(packageName.isEmpty() ? name : packageName + "." + name);
                    List<Integer> arguments = file.list(initializer, ARGUMENTS);
                    int members = arguments.size() == 1 && file.is(arguments.get(0), IDENTIFIER) ? classDeclaration(file, file.text(arguments.get(0))) : 0;
                    if (members != 0) {
                        memberClasses.put(name, members);
                    }
                }
            }
        }
    }

    /** The class a file declares under a name, or 0. */
    private static int classDeclaration(TscSourceFile file, @Nullable String name) {
        for (int statement : file.list(file.root(), STATEMENTS)) {
            if (file.is(statement, "ClassDeclaration") && name != null && name.equals(file.text(file.child(statement, "name")))) {
                return statement;
            }
        }
        return 0;
    }

    /**
     * Reads the calls that put annotations on an interface or an alias of an object type, which can carry no
     * decorator: {@code annotated<Book>({ title: NotBlank })}, a statement at the top of the module, with the
     * annotations of the type before those of its properties where it has any.
     */
    void findShapeAnnotations(TscTypeReader.FileScope scope) {
        TscSourceFile file = scope.file();
        for (int statement : file.list(file.root(), STATEMENTS)) {
            int call = file.is(statement, "ExpressionStatement") ? file.child(statement, EXPRESSION) : 0;
            TscSymbolResolver.Resolved callee = file.is(call, CALL_EXPRESSION) ? symbols.resolved(file, file.child(call, EXPRESSION)) : null;
            List<Integer> typeArguments = file.list(call, TYPE_ARGUMENTS);
            if (callee == null || !callee.qualifiedName().equals(TscSymbolResolver.HELPER_MODULE + TscSymbolResolver.ANNOTATED_FUNCTION) || typeArguments.size() != 1
                || !file.is(typeArguments.get(0), "TypeReference")) {
                continue;
            }
            String name = file.text(file.child(typeArguments.get(0), "typeName"));
            if (name == null) {
                continue;
            }
            String kind = declaredKind(file, name);
            if (!INTERFACE_DECLARATION.equals(kind) && !"TypeAliasDeclaration".equals(kind)) {
                throw new TypeScriptCompilationException(List.of(file.fileName() + ": annotated() puts annotations on an interface or an alias that the same module declares, and ["
                    + name + "] is " + (kind == null ? "declared by another: call it there" : "a class, which carries its annotations as decorators") + ": " + file.sourceText(call).strip()));
            }
            List<Annotation> ofType = new ArrayList<>();
            Map<String, List<Annotation>> ofProperties = new LinkedHashMap<>();
            for (int argument : file.list(call, ARGUMENTS)) {
                if (!file.is(argument, "ObjectLiteralExpression")) {
                    ofType.addAll(annotationsOf(scope, argument));
                    continue;
                }
                for (int property : file.list(argument, "properties")) {
                    String propertyName = file.is(property, "PropertyAssignment") ? file.text(file.child(property, "name")) : null;
                    if (propertyName != null) {
                        ofProperties.computeIfAbsent(propertyName, ignored -> new ArrayList<>()).addAll(annotationsOf(scope, file.child(property, INITIALIZER)));
                    }
                }
            }
            ShapeAnnotations known = scope.shapeAnnotations().get(name);
            if (known != null) {
                // a second call for the type adds to the first
                ofType.addAll(0, known.ofType());
                known.ofProperties().forEach((property, annotations) -> ofProperties.computeIfAbsent(property, ignored -> new ArrayList<>()).addAll(0, annotations));
            }
            scope.shapeAnnotations().put(name, new ShapeAnnotations(ofType, ofProperties));
        }
    }

    // What declares a name at the top of the module, or null where nothing does
    private static @Nullable String declaredKind(TscSourceFile file, String name) {
        for (int statement : file.list(file.root(), STATEMENTS)) {
            String kind = file.kindName(statement);
            if (Set.of(INTERFACE_DECLARATION, "TypeAliasDeclaration", "ClassDeclaration").contains(kind) && name.equals(file.text(file.child(statement, "name")))) {
                return kind;
            }
        }
        return null;
    }

    // One annotation, or several in an array
    private List<Annotation> annotationsOf(TscTypeReader.FileScope scope, int expression) {
        TscSourceFile file = scope.file();
        List<Annotation> annotations = new ArrayList<>();
        for (int written : file.is(expression, "ArrayLiteralExpression") ? file.list(expression, ELEMENTS) : List.of(expression)) {
            Annotation annotation = annotation(scope, written);
            if (annotation != null) {
                annotations.add(annotation);
            }
        }
        return annotations;
    }

    static List<Annotation> shapeAnnotations(TscTypeReader.FileScope scope, String name, List<Annotation> written) {
        ShapeAnnotations added = scope.shapeAnnotations().get(name);
        if (added == null || added.ofType().isEmpty()) {
            return written;
        }
        List<Annotation> all = new ArrayList<>(written);
        all.addAll(added.ofType());
        return all;
    }

    List<Annotation> annotations(TscTypeReader.FileScope scope, int declaration) {
        TscSourceFile file = scope.file();
        List<Annotation> annotations = new ArrayList<>();
        for (int modifier : file.list(declaration, "modifiers")) {
            if (!file.is(modifier, "Decorator")) {
                continue;
            }
            int expression = file.child(modifier, EXPRESSION);
            Annotation annotation = annotation(scope, expression);
            if (annotation != null) {
                annotations.add(annotation);
            } else {
                refuseBoundAnnotation(file, scope.packageName(), expression);
            }
        }
        return annotations;
    }

    // A constant that holds an annotation called with its members, const MAIN = Named("main"), runs as a decorator and
    // says nothing to the build, which reads annotations where they are written
    private void refuseBoundAnnotation(TscSourceFile file, String packageName, int expression) {
        String name = file.is(expression, IDENTIFIER) ? file.text(expression) : null;
        if (name == null) {
            return;
        }
        for (int statement : file.list(file.root(), STATEMENTS)) {
            for (int declaration : file.is(statement, "VariableStatement") ? file.list(file.child(statement, "declarationList"), "declarations") : List.<Integer>of()) {
                int initializer = file.child(declaration, INITIALIZER);
                String called = file.is(initializer, CALL_EXPRESSION) ? file.text(file.child(initializer, EXPRESSION)) : null;
                TscSymbolResolver.Resolved callee = name.equals(file.text(file.child(declaration, "name"))) && called != null ? symbols.typeWithoutValue(file, called) : null;
                if (callee != null && annotationName(callee.qualifiedName(), packageName, sourceRoot, declaredAnnotations) != null) {
                    throw new TypeScriptCompilationException(List.of(file.fileName() + ": the decorator @" + name + " is an annotation that is bound to a name, which the build does "
                        + "not read. Write the annotation where it applies: @" + file.sourceText(initializer).strip()));
                }
            }
        }
    }

    /** The annotation an expression applies: its name alone, or a call with its members. Null for any other decorator. */
    @Nullable Annotation annotation(TscTypeReader.FileScope scope, int expression) {
        TscSourceFile file = scope.file();
        boolean called = file.is(expression, CALL_EXPRESSION);
        TscSymbolResolver.Resolved callee = symbols.resolved(file, called ? file.child(expression, EXPRESSION) : expression);
        String name = callee == null ? null : annotationName(callee.qualifiedName(), scope.packageName(), sourceRoot, declaredAnnotations);
        if (name == null) {
            // a decorator of the application itself: it runs, and says nothing to the build
            return null;
        }
        Map<String, Object> members = new LinkedHashMap<>();
        if (called) {
            List<Integer> arguments = file.list(expression, ARGUMENTS);
            if (arguments.size() == 1 && file.is(arguments.get(0), "ObjectLiteralExpression")) {
                for (int property : file.list(arguments.get(0), "properties")) {
                    String member = file.is(property, "PropertyAssignment") ? file.text(file.child(property, "name")) : null;
                    if (member != null) {
                        members.put(member, value(scope, file.child(property, INITIALIZER)));
                    }
                }
            } else if (!arguments.isEmpty()) {
                members.put("value", value(scope, arguments.get(0)));
            }
        }
        return new Annotation(name, members);
    }

    /** The Java annotation type a name refers to: one of the class path, or one the sources declare. */
    static @Nullable String annotationName(String qualified, String packageName, String sourceRoot, Set<String> declaredAnnotations) {
        if (qualified.startsWith(TscSymbolResolver.JAVA_MODULE)) {
            return TscSymbolResolver.javaName(qualified);
        }
        String declared;
        if (qualified.startsWith("\"")) {
            int end = qualified.lastIndexOf("\".");
            if (end < 1) {
                // a module, and no type of one
                return null;
            }
            String declaringPackage = TypeScriptModelExtractor.packageOf(qualified.substring(1, end), sourceRoot);
            declared = (declaringPackage.isEmpty() ? "" : declaringPackage + ".") + qualified.substring(end + 2);
        } else {
            declared = packageName.isEmpty() ? qualified : packageName + "." + qualified;
        }
        return declaredAnnotations.contains(declared) ? declared : null;
    }

    /**
     * Reads the declaration of an annotation. {@code annotation<Members>(Stereotype, ...)} declares the members by
     * its type argument and the annotations of the annotation by its arguments; a member that may be left out has
     * an empty default. {@code annotation(MembersClass)} hands both to a class, which can also say what a member
     * defaults to and is annotated with.
     */
    Type annotationType(TscTypeReader.FileScope scope, String name, int call, Map<String, Integer> memberClasses) {
        TscSourceFile file = scope.file();
        Integer membersClass = memberClasses.get(name);
        if (membersClass != null) {
            return annotationType(scope, name, membersClass, annotations(scope, membersClass));
        }
        List<Annotation> stereotypes = new ArrayList<>();
        for (int argument : file.list(call, ARGUMENTS)) {
            Annotation stereotype = annotation(scope, argument);
            if (stereotype == null) {
                throw new TypeScriptCompilationException(List.of(file.fileName() + ": the annotation " + name
                    + " is declared by the annotations it carries, or by one class of the same file: " + file.sourceText(argument).strip()));
            }
            stereotypes.add(stereotype);
        }
        List<Method> members = new ArrayList<>();
        Map<String, Object> defaults = new LinkedHashMap<>();
        List<Integer> typeArguments = file.list(call, TYPE_ARGUMENTS);
        for (int signature : typeArguments.isEmpty() ? List.<Integer>of() : memberSignatures(file, typeArguments.get(0))) {
            String member = file.is(signature, "PropertySignature") ? file.text(file.child(signature, "name")) : null;
            if (member == null) {
                continue;
            }
            int declaredType = file.child(signature, "type");
            TypeReference type = declaredType == 0 ? TypeReference.of(JAVA_STRING) : types.type(scope, declaredType);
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
        return new Type(scope.packageName(), name, TypeKind.ANNOTATION, List.of(), null, List.of(), stereotypes, null, members, List.of(), defaults, null, List.of());
    }

    /**
     * Reads the class form: the properties of the class are the members, an initializer is the default of a
     * member, and the decorators of a property are the annotations of the member.
     */
    private Type annotationType(TscTypeReader.FileScope scope, String name, Integer membersClass, List<Annotation> stereotypes) {
        TscSourceFile file = scope.file();
        List<Method> members = new ArrayList<>();
        Map<String, Object> defaults = new LinkedHashMap<>();
        for (int property : file.list(membersClass, MEMBERS)) {
            String member = file.is(property, "PropertyDeclaration") ? file.text(file.child(property, "name")) : null;
            if (member == null) {
                throw new TypeScriptCompilationException(List.of(file.fileName() + ": the class that declares the annotation " + name
                    + " can only have properties: " + file.sourceText(property).strip()));
            }
            int initializer = file.child(property, INITIALIZER);
            Object defaultValue = initializer == 0 ? null : value(scope, initializer);
            int declaredType = file.child(property, "type");
            TypeReference type = declaredType != 0 ? types.type(scope, declaredType) : literalType(defaultValue);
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
            members.add(new Method(member, false, true, List.of(), List.of(), type, annotations(scope, property)));
        }
        return new Type(scope.packageName(), name, TypeKind.ANNOTATION, List.of(), null, List.of(), stereotypes, null, members, List.of(), defaults, null, List.of());
    }

    private static TypeReference literalType(@Nullable Object value) {
        return TypeReference.of(value instanceof Boolean ? BOOLEAN : value instanceof Number ? DOUBLE : JAVA_STRING);
    }

    /** The members of a type literal, or of an interface of this file that a type names. */
    private static List<Integer> memberSignatures(TscSourceFile file, int typeNode) {
        if (file.is(typeNode, "TypeLiteral")) {
            return file.list(typeNode, MEMBERS);
        }
        if (file.is(typeNode, "TypeReference")) {
            String name = file.text(file.child(typeNode, "typeName"));
            for (int statement : file.list(file.root(), STATEMENTS)) {
                if (file.is(statement, INTERFACE_DECLARATION) && name != null && name.equals(file.text(file.child(statement, "name")))) {
                    return file.list(statement, MEMBERS);
                }
            }
        }
        throw new TypeScriptCompilationException(List.of(file.fileName() + ": the members of an annotation are declared by a type literal"
            + " or an interface of the same file: " + file.sourceText(typeNode).strip()));
    }

    private static @Nullable Object emptyValue(TypeReference type) {
        return switch (type.name()) {
            case JAVA_STRING -> "";
            case "int", "long", DOUBLE -> 0L;
            case BOOLEAN -> false;
            case "java.util.List" -> List.of();
            default -> null;
        };
    }

    Object value(TscTypeReader.FileScope scope, int node) {
        TscSourceFile file = scope.file();
        if (file.is(node, CALL_EXPRESSION)) {
            // another annotation with its members, as a member of Java takes one
            Annotation nested = annotation(scope, node);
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
                Object operand = value(scope, file.child(node, "operand"));
                String operator = String.valueOf(file.operatorName(node));
                if (operator.equals("MinusToken") && operand instanceof Long integer) {
                    return -integer;
                }
                if (operator.equals("MinusToken") && operand instanceof Double fraction) {
                    return -fraction;
                }
                if (operator.equals("PlusToken") && operand instanceof Number) {
                    return operand;
                }
                // JavaScript complements the 32 bits of an integer
                if (operator.equals("TildeToken") && operand instanceof Long integer && integer == integer.intValue()) {
                    return (long) ~integer.intValue();
                }
            }
            case "ArrayLiteralExpression" -> {
                List<Object> elements = new ArrayList<>();
                for (int element : file.list(node, ELEMENTS)) {
                    elements.add(value(scope, element));
                }
                return elements;
            }
            case "PropertyAccessExpression" -> {
                // a constant of a TypeScript class is its value. A member of an enum has a value too, and is
                // the constant of the Java enum: what the annotation takes is decided where its type is known.
                TscSymbolResolver.Resolved owner = symbols.resolved(file, file.child(node, EXPRESSION));
                Object literal = owner == null || (owner.flags() & TscSymbolResolver.SYMBOL_ENUM) != 0 ? null : symbols.literal(file.handle(file.child(node, "name")));
                if (literal != null) {
                    return literal instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue()) ? (Object) number.longValue() : literal;
                }
                // a class that another declares, as MethodOrderer.OrderAnnotation, or an annotation of Java that
                // one declares, as Mapper.Mapping, which is a function
                TscSymbolResolver.Resolved declared = symbols.resolved(file, node);
                if (declared != null && ((declared.flags() & TscSymbolResolver.SYMBOL_CLASS) != 0
                    || declared.qualifiedName().startsWith(TscSymbolResolver.JAVA_MODULE) && (declared.flags() & TscSymbolResolver.SYMBOL_JAVA_TYPE) != 0)) {
                    String nested = types.typeName(scope, node);
                    if (nested != null) {
                        return new ClassValue(nested);
                    }
                }
                // a constant of an enum, or of a Java type
                String type = types.typeName(scope, file.child(node, EXPRESSION));
                String constant = file.text(file.child(node, "name"));
                if (type != null && constant != null) {
                    // a member of an enum of the sources is the constant of Java that is named after it
                    String named = owner != null && (owner.flags() & TscSymbolResolver.SYMBOL_ENUM) != 0
                        && !owner.qualifiedName().startsWith(TscSymbolResolver.JAVA_MODULE) ? TypeScriptModelExtractor.constantName(constant) : null;
                    return new EnumValue(type, named == null ? constant : named);
                }
            }
            case IDENTIFIER -> {
                Object literal = symbols.literal(file.handle(node));
                if (literal != null) {
                    return literal instanceof Number number && number.doubleValue() == Math.rint(number.doubleValue()) ? (Object) number.longValue() : literal;
                }
                String type = types.typeName(scope, node);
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

    // The call of the decorator of the helper module that has a schema check a parameter, @Checked(Draft), or zero
    int check(TscSourceFile file, int parameter) {
        for (int modifier : file.list(parameter, "modifiers")) {
            int expression = file.is(modifier, "Decorator") ? file.child(modifier, EXPRESSION) : 0;
            if (expression == 0 || !file.is(expression, CALL_EXPRESSION)) {
                continue;
            }
            TscSymbolResolver.Resolved callee = symbols.resolved(file, file.child(expression, EXPRESSION));
            if (callee != null && callee.qualifiedName().equals(TscSymbolResolver.HELPER_MODULE + PackageTypes.CHECKED)) {
                return expression;
            }
        }
        return 0;
    }

    // What the schema of a check takes, as far as Java has a type for it: the type argument of the decorator,
    // which the build writes where the source leaves it to the compiler. A visitor that describes the
    // application reads it from the annotation.
    Map<String, Object> checkedInput(TscTypeReader.FileScope scope, int check) {
        List<Integer> typeArguments = scope.file().list(check, TYPE_ARGUMENTS);
        TypeReference input = typeArguments.isEmpty() ? TypeReference.OBJECT : types.type(scope, typeArguments.get(0));
        boolean named = !input.typeVariable() && input.arguments().isEmpty() && !input.equals(TypeReference.OBJECT) && !input.equals(TypeReference.OBJECT.asNullable())
            && input.name().indexOf('[') < 0 && !Set.of(DOUBLE, BOOLEAN, "int", "long", "void").contains(input.name());
        return named ? Map.of("input", new ClassValue(input.name())) : Map.of();
    }

    // The Java exceptions the documentation comment of a method says it throws: @throws {IOException}, or as
    // TSDoc writes it, @throws IOException. A simple name is a type the file imports from Java, a type only
    // included; any other name is taken as qualified where it has a dot, and is no Java exception otherwise.
    static List<String> thrown(TscSourceFile file, int member, Supplier<Map<String, String>> javaNames) {
        List<String> thrown = new ArrayList<>();
        for (int child : file.children(member)) {
            if (!file.is(child, JSDOC)) {
                continue;
            }
            Matcher tag = THROWS_TAG.matcher(TypeScriptDocumentation.clean(file.sourceText(child)));
            while (tag.find()) {
                String name = tag.group(1) != null ? tag.group(1) : tag.group(2);
                String imported = javaNames.get().get(name);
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
    static Map<String, String> javaNames(TscSourceFile file) {
        Map<String, String> names = new HashMap<>();
        for (int statement : file.list(file.root(), STATEMENTS)) {
            String specifier = file.is(statement, "ImportDeclaration") ? file.text(file.child(statement, "moduleSpecifier")) : null;
            int clause = file.child(statement, "importClause");
            if (specifier == null || !specifier.startsWith(TscSymbolResolver.JAVA_SCHEME) || clause == 0) {
                continue;
            }
            for (int element : file.list(file.child(clause, "namedBindings"), ELEMENTS)) {
                int imported = file.child(element, "propertyName");
                String importedName = file.text(imported != 0 ? imported : file.child(element, "name"));
                String localName = file.text(file.child(element, "name"));
                if (importedName != null && localName != null) {
                    names.put(localName, specifier.substring(TscSymbolResolver.JAVA_SCHEME.length()) + "." + importedName);
                }
            }
        }
        return names;
    }

    // Notes the documentation comment of a declaration: the last one written before it. The compiler hands it
    // over as a node of the declaration.
    static void document(TscSourceFile file, Map<String, String> documentation, String key, int node) {
        int comment = 0;
        for (int child : node == 0 ? List.<Integer>of() : file.children(node)) {
            if (file.is(child, JSDOC)) {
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

    // and that of a method or a constructor, with the comments its parameters have of their own
    static void documentCallable(TscSourceFile file, Map<String, String> documentation, String key, int member) {
        document(file, documentation, key, member);
        for (int parameter : file.list(member, "parameters")) {
            int name = file.child(parameter, "name");
            if (file.is(name, IDENTIFIER)) {
                document(file, documentation, key + "(" + file.text(name) + ")", parameter);
            }
        }
    }

    // Whether the documentation comment of a declaration carries the tag @LoopLocal
    static boolean isLoopLocal(TscSourceFile file, int node) {
        for (int child : file.children(node)) {
            if (file.is(child, JSDOC) && LOOP_LOCAL_TAG.matcher(file.sourceText(child)).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The annotations a module puts on an interface or an alias of an object type.
     *
     * @param ofType Those of the type
     * @param ofProperties Those of its properties, by the name of the property
     */
    record ShapeAnnotations(List<Annotation> ofType, Map<String, List<Annotation>> ofProperties) {
    }
}
