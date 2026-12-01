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
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.StaticCall;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.compiler.api.TscSourceFile;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Extracts fields, methods, constructor {@code super()} arguments, and literal/factory initializers
 * from TypeScript class and interface member AST nodes.
 */
@Internal
final class TscMemberReader {

    private static final String MEMBERS = "members";
    private static final String PARAMETERS = "parameters";
    private static final String EXPRESSION = "expression";
    private static final String ARGUMENTS = "arguments";
    private static final String CONSTRUCTOR = "Constructor";
    private static final String PROPERTY_DECLARATION = "PropertyDeclaration";
    private static final String IDENTIFIER = "Identifier";
    private static final String NUMERIC_LITERAL = "NumericLiteral";
    private static final String TRUE_KEYWORD = "TrueKeyword";
    private static final String STATIC_KEYWORD = "StaticKeyword";
    private static final String READONLY_KEYWORD = "ReadonlyKeyword";
    private static final String PRIVATE_KEYWORD = "PrivateKeyword";
    private static final String PROTECTED_KEYWORD = "ProtectedKeyword";

    private static final String PROVIDED_FUNCTION = "provided";

    private final TscSymbolResolver symbols;
    private final TscTypeReader types;
    private final TscDecoratorReader decorators;

    TscMemberReader(TscSymbolResolver symbols, TscTypeReader types, TscDecoratorReader decorators) {
        this.symbols = symbols;
        this.types = types;
        this.decorators = decorators;
    }

    /** The fields of a class and the properties its constructor declares, with whether a method assigns them. */
    List<Field> fields(TscTypeReader.FileScope scope, int declaration) {
        TscSourceFile file = scope.file();
        String currentClass = file.text(file.child(declaration, "name"));
        TypeScriptAssignments assignments = new TypeScriptAssignments(file, currentClass);
        for (int member : file.list(declaration, MEMBERS)) {
            // what the constructor assigns is how the object starts, not a change to it
            if (!file.is(member, CONSTRUCTOR)) {
                assignments.ofMember(member);
            }
        }
        List<Field> fields = new ArrayList<>();
        for (int member : file.list(declaration, MEMBERS)) {
            if (file.is(member, PROPERTY_DECLARATION)) {
                String name = file.text(file.child(member, "name"));
                if (name != null) {
                    TypeScriptModelExtractor.mark(file, scope.lines(), currentClass + "." + name, file.child(member, "name"));
                    TscDecoratorReader.document(file, scope.documentation(), currentClass + "." + name, member);
                    fields.add(new Field(name, types.declaredType(scope, member), TscTypeReader.hasModifier(file, member, STATIC_KEYWORD),
                        TscTypeReader.hasModifier(file, member, READONLY_KEYWORD), isPublic(file, member) && !name.startsWith("#"),
                        assignments.isReassigned(name, member), false, decorators.annotations(scope, member)));
                }
            } else if (file.is(member, CONSTRUCTOR)) {
                for (int parameter : file.list(member, PARAMETERS)) {
                    String name = file.text(file.child(parameter, "name"));
                    boolean property = TscTypeReader.hasModifier(file, parameter, "PublicKeyword")
                        || TscTypeReader.hasModifier(file, parameter, PRIVATE_KEYWORD)
                        || TscTypeReader.hasModifier(file, parameter, PROTECTED_KEYWORD)
                        || TscTypeReader.hasModifier(file, parameter, READONLY_KEYWORD);
                    if (property && name != null) {
                        fields.add(new Field(name, types.declaredType(scope, parameter), false, TscTypeReader.hasModifier(file, parameter, READONLY_KEYWORD),
                            isPublic(file, parameter), assignments.isReassigned(name, parameter), true, decorators.annotations(scope, parameter)));
                    }
                }
            }
        }
        return fields;
    }

    Method method(TscTypeReader.FileScope scope, int member, String name, boolean inInterface, Supplier<Map<String, String>> javaNames) {
        TscSourceFile file = scope.file();
        List<Parameter> parameters = new ArrayList<>();
        for (int parameter : file.list(member, PARAMETERS)) {
            int parameterName = file.child(parameter, "name");
            String text = file.is(parameterName, IDENTIFIER) ? file.text(parameterName) : null;
            List<Annotation> annotations = decorators.annotations(scope, parameter);
            int check = decorators.check(file, parameter);
            // Java hands a parameter that a schema checks over as it arrived, and the schema says what the
            // method is given: the declared type is that of the schema's result, which Java has no value of
            TypeReference declared = check != 0 ? TypeReference.OBJECT.asNullable() : types.declaredType(scope, parameter);
            if (check != 0) {
                annotations.add(new Annotation(TypeScriptModel.CHECKED, decorators.checkedInput(scope, check)));
            }
            parameters.add(new Parameter(text != null ? text : "arg" + parameters.size(), declared, annotations,
                file.child(parameter, "dotDotDotToken") != 0, file.child(parameter, "initializer") != 0));
        }
        int returnNode = file.child(member, "type");
        boolean isConstructor = name.equals("constructor");
        TypeReference returnType = returnNode != 0 ? types.type(scope, returnNode) : isConstructor ? TypeReference.VOID : TypeReference.OBJECT;
        // a method whose body only says that the framework provides it is abstract to Java, like one TypeScript
        // was told to accept a decorator on
        boolean isAbstract = inInterface || TscTypeReader.hasModifier(file, member, "AbstractKeyword") || isProvided(file, member);
        return new Method(name, TscTypeReader.hasModifier(file, member, STATIC_KEYWORD), isAbstract, types.typeParameters(scope, member), parameters, returnType,
            decorators.annotations(scope, member)).withThrown(TscDecoratorReader.thrown(file, member, javaNames));
    }

    /**
     * What the fields of a class start as, where that is written as a literal: {@code limit: int = 10}, or
     * {@code constructor(public axles: int = 2)}. Java creates the object of a data class too, when it binds the
     * configuration to one or instantiates one through its introspection, and gives the field that value then.
     */
    Map<String, Object> initialValues(TscTypeReader.FileScope scope, int declaration) {
        TscSourceFile file = scope.file();
        Map<String, Object> values = new LinkedHashMap<>();
        for (int member : file.list(declaration, MEMBERS)) {
            if (file.is(member, PROPERTY_DECLARATION) && !TscTypeReader.hasModifier(file, member, STATIC_KEYWORD)) {
                initialValue(scope, values, member);
            } else if (file.is(member, CONSTRUCTOR)) {
                for (int parameter : file.list(member, PARAMETERS)) {
                    if (TscTypeReader.hasModifier(file, parameter, "PublicKeyword")
                        || TscTypeReader.hasModifier(file, parameter, PRIVATE_KEYWORD)
                        || TscTypeReader.hasModifier(file, parameter, PROTECTED_KEYWORD)
                        || TscTypeReader.hasModifier(file, parameter, READONLY_KEYWORD)) {
                        initialValue(scope, values, parameter);
                    }
                }
            }
        }
        return values;
    }

    void initialValue(TscTypeReader.FileScope scope, Map<String, Object> values, int declaration) {
        TscSourceFile file = scope.file();
        String name = file.text(file.child(declaration, "name"));
        int initializer = file.child(declaration, "initializer");
        if (name == null || initializer == 0) {
            return;
        }
        boolean negative = file.is(initializer, "PrefixUnaryExpression") && file.is(file.child(initializer, "operand"), NUMERIC_LITERAL)
            && file.sourceText(initializer).strip().startsWith("-");
        switch (negative ? NUMERIC_LITERAL : file.kindName(initializer)) {
            case "StringLiteral", "NoSubstitutionTemplateLiteral", NUMERIC_LITERAL, TRUE_KEYWORD, "FalseKeyword" -> values.put(name, decorators.value(scope, initializer));
            case "NewExpression" -> {
                // an object of a class created with nothing, which Java can create too where the class is data
                int created = file.child(initializer, EXPRESSION);
                String type = file.list(initializer, ARGUMENTS).isEmpty() && (file.is(created, IDENTIFIER) || file.is(created, "PropertyAccessExpression"))
                    ? types.typeName(scope, created) : null;
                if (type != null) {
                    values.put(name, new ClassValue(type));
                }
            }
            case "CallExpression" -> {
                // what a static method of a Java type returns, which Java can call too
                int callee = file.child(initializer, EXPRESSION);
                TscSymbolResolver.Resolved owner = file.is(callee, "PropertyAccessExpression") && file.list(initializer, ARGUMENTS).isEmpty()
                    ? symbols.resolved(file, file.child(callee, EXPRESSION)) : null;
                String method = file.text(file.child(callee, "name"));
                if (owner != null && method != null && file.is(declaration, PROPERTY_DECLARATION) && owner.qualifiedName().startsWith(TscSymbolResolver.JAVA_MODULE)) {
                    values.put(name, new StaticCall(TscSymbolResolver.javaName(owner.qualifiedName()), method));
                }
            }
            default -> {
                // anything else is worked out when the object is created, which only JavaScript does
            }
        }
    }

    static Method asProtected(Method method) {
        return new Method(method.name(), method.isStatic(), method.isAbstract(), method.typeParameters(), method.parameters(), method.returnType(),
            method.annotations(), true, method.property(), method.thrown());
    }

    // What a constructor passes to super(), as far as it can be told without running the constructor
    static SuperArgument superArgument(TscSourceFile file, int node, Method constructor) {
        String text = file.text(node);
        if (file.is(node, IDENTIFIER) && text != null) {
            if (text.equals("undefined")) {
                return new SuperArgument(SuperArgument.Kind.NULL, text);
            }
            boolean parameter = constructor.parameters().stream().anyMatch(declared -> declared.name().equals(text));
            return new SuperArgument(parameter ? SuperArgument.Kind.PARAMETER : SuperArgument.Kind.OTHER, text);
        }
        if ((file.is(node, "StringLiteral") || file.is(node, "NoSubstitutionTemplateLiteral")) && text != null) {
            return new SuperArgument(SuperArgument.Kind.STRING, text);
        }
        if (file.is(node, NUMERIC_LITERAL) && text != null) {
            return new SuperArgument(SuperArgument.Kind.NUMBER, text);
        }
        String operator = file.is(node, "PrefixUnaryExpression") ? file.operatorName(node) : null;
        if ("MinusToken".equals(operator) || "PlusToken".equals(operator)) {
            int operand = file.child(node, "operand");
            if (file.is(operand, NUMERIC_LITERAL) && file.text(operand) != null) {
                return new SuperArgument(SuperArgument.Kind.NUMBER, ("MinusToken".equals(operator) ? "-" : "") + file.text(operand));
            }
        }
        if (file.is(node, TRUE_KEYWORD) || file.is(node, "FalseKeyword")) {
            return new SuperArgument(SuperArgument.Kind.BOOLEAN, String.valueOf(file.is(node, TRUE_KEYWORD)));
        }
        if (file.is(node, "NullKeyword")) {
            return new SuperArgument(SuperArgument.Kind.NULL, "null");
        }
        return new SuperArgument(SuperArgument.Kind.OTHER, file.sourceText(node).strip());
    }

    private static boolean isPublic(TscSourceFile file, int declaration) {
        return !TscTypeReader.hasModifier(file, declaration, PRIVATE_KEYWORD) && !TscTypeReader.hasModifier(file, declaration, PROTECTED_KEYWORD);
    }

    // Whether the body of a method is one call of the helper that says the framework provides the method
    private static boolean isProvided(TscSourceFile file, int member) {
        int body = file.child(member, "body");
        String helper = providedHelper(file);
        if (body == 0 || helper == null) {
            return false;
        }
        List<Integer> statements = file.list(body, "statements");
        if (statements.size() != 1 || !(file.is(statements.get(0), "ReturnStatement") || file.is(statements.get(0), "ExpressionStatement"))) {
            return false;
        }
        int call = file.child(statements.get(0), EXPRESSION);
        int callee = file.is(call, "CallExpression") ? file.child(call, EXPRESSION) : 0;
        return file.is(callee, IDENTIFIER) && helper.equals(file.text(callee)) && file.list(call, ARGUMENTS).isEmpty();
    }

    // The name the file imports the helper by, or null if it does not import it
    private static @Nullable String providedHelper(TscSourceFile file) {
        for (int statement : file.list(file.root(), "statements")) {
            if (!file.is(statement, "ImportDeclaration") || !TscSymbolResolver.HELPER_MODULE_NAME.equals(file.text(file.child(statement, "moduleSpecifier")))) {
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
}
