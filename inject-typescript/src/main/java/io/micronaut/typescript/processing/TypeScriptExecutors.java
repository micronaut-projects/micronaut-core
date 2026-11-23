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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.polyglot.processing.JavaSignatures;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.EnumValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.StaticCall;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the methods of a TypeScript class that are marked to run on an executor, with {@code @ExecuteOn} on the
 * method or on the class. Whoever reads the annotation, as the HTTP server does for a route, calls the method on a
 * thread of that executor. The generated type tells the run time which methods those are, so that such a call runs in
 * a worker context of the executor and is not carried back to an event loop.
 */
@Internal
final class TypeScriptExecutors {

    private static final String EXECUTE_ON = "io.micronaut.scheduling.annotation.ExecuteOn";
    private static final String VALUE = "value";
    private static final String CREATOR = "io.micronaut.core.annotation.Creator";

    private TypeScriptExecutors() {
    }

    /**
     * @param bean What creates the run-time object of a bean
     * @param beanType The type of the run-time object
     * @param declared The class
     * @param types The classes of the compilation by their Java names, for the methods the class inherits
     * @param elements The Java types of the compilation, for a name that is a constant of one
     * @return The expression, which names the methods marked to run on an executor where there are any
     */
    static ExpressionDef executedOn(ExpressionDef bean, ClassTypeDef beanType, @Nullable Type declared, Map<String, Type> types, Elements elements) {
        ExpressionDef marked = bean;
        for (Map.Entry<String, List<String>> executor : methods(declared, types, elements).entrySet()) {
            List<ExpressionDef> named = new ArrayList<>();
            named.add(ExpressionDef.constant(executor.getKey()));
            executor.getValue().forEach(method -> named.add(ExpressionDef.constant(method)));
            marked = marked.invoke("executedOn", beanType, named);
        }
        return marked;
    }

    /**
     * @param declared A class
     * @param types The classes of the compilation by their Java names
     * @param elements The Java types of the compilation
     * @return The names of its methods that are marked to run on an executor, by the name of the executor. A method
     *     is marked by its own annotation, and otherwise by that of the class the bean is of: Java reads an
     *     annotation of a type from that type alone, and a method the class inherits is a method of the bean.
     */
    static Map<String, List<String>> methods(@Nullable Type declared, Map<String, Type> types, Elements elements) {
        Map<String, List<String>> marked = new LinkedHashMap<>();
        if (declared == null) {
            return marked;
        }
        String ofClass = executor(declared.annotations(), elements);
        Set<String> seen = new HashSet<>();
        Set<String> visited = new HashSet<>();
        Type current = declared;
        while (current != null && visited.add(current.packageName() + "." + current.name())) {
            for (Method method : current.methods()) {
                // the method of the most derived class is the one that runs
                if (method.isStatic() || method.property() != null || !seen.add(method.name())) {
                    continue;
                }
                String ofMethod = executor(method.annotations(), elements);
                String executor = ofMethod != null ? ofMethod : ofClass;
                if (executor != null) {
                    marked.computeIfAbsent(executor, ignored -> new ArrayList<>()).add(method.name());
                }
            }
            current = current.superclass() == null ? null : types.get(current.superclass().name());
        }
        return marked;
    }

    /**
     * @param written What a field of a class starts as where the source writes a literal, or null
     * @param type The name of the Java type of the field
     * @return The literal as Java writes it for a field of that type, or null where there is none or the two do
     *     not agree
     */
    static @Nullable ExpressionDef initialValue(@Nullable Object written, String type) {
        return switch (type) {
            case "int", "java.lang.Integer" -> written instanceof Number number ? ExpressionDef.primitiveConstant(number.intValue()) : null;
            case "long", "java.lang.Long" -> written instanceof Number number ? ExpressionDef.primitiveConstant(number.longValue()) : null;
            case "double", "java.lang.Double" -> written instanceof Number number ? ExpressionDef.primitiveConstant(number.doubleValue()) : null;
            case "boolean", "java.lang.Boolean" -> written instanceof Boolean ? ExpressionDef.primitiveConstant(written) : null;
            case "java.lang.String" -> written instanceof String ? ExpressionDef.constant(written) : null;
            default -> null;
        };
    }

    /**
     * The builder of Java a field starts as, which Java creates too: with its constructor, or with the static method
     * that the class calls. Anything else the class starts the field as only JavaScript knows.
     *
     * @param environment The types of the compilation
     * @param written What the class starts the field as, as the model has it
     * @param type The type of the field
     * @return What the field of the Java type starts as, or null if Java cannot create it
     */
    static @Nullable ExpressionDef javaBuilder(TypeScriptProcessingEnvironment environment, @Nullable Object written, ClassElement type) {
        if (type instanceof TypeScriptClassElement || !(JavaSignatures.sourceSignatureType(type) instanceof ClassTypeDef builder)) {
            return null;
        }
        if (written instanceof ClassValue created && created.name().replace('$', '.').equals(type.getName().replace('$', '.'))) {
            return type.isAbstract() || type.getDefaultConstructor().filter(constructor -> constructor.isPublic()).isEmpty() ? null : builder.instantiate();
        }
        if (written instanceof StaticCall call) {
            ClassElement owner = environment.findJavaType(call.type()).orElse(null);
            if (owner != null && owner.getEnclosedElement(ElementQuery.ALL_METHODS.onlyStatic().named(call.method())
                .filter(method -> method.getParameters().length == 0 && method.getReturnType().isAssignable(type))).isPresent()
                && JavaSignatures.sourceSignatureType(owner) instanceof ClassTypeDef declaring) {
                return declaring.invokeStatic(call.method(), builder);
            }
        }
        return null;
    }

    /**
     * @param method A static method
     * @return Whether Micronaut creates the bean with it: what it returns is the object of the bean, as what a
     *     method of a factory returns is
     */
    static boolean isCreator(MethodElement method) {
        return method.getNativeType() instanceof Method declared && declared.annotations().stream().anyMatch(annotation -> annotation.name().equals(CREATOR));
    }

    /**
     * @param method A method
     * @return Whether its last parameter takes the arguments that are left, each of which is one to JavaScript
     */
    static boolean isRest(MethodElement method) {
        return method.getNativeType() instanceof Method declared && !declared.parameters().isEmpty() && declared.parameters().get(declared.parameters().size() - 1).rest();
    }

    private static @Nullable String executor(List<Annotation> annotations, Elements elements) {
        for (Annotation annotation : annotations) {
            if (!annotation.name().equals(EXECUTE_ON)) {
                continue;
            }
            Object value = annotation.members().get(VALUE);
            // the name is written as it is, or as the constant of a Java type that holds it, as TaskExecutors.IO
            Object name = value instanceof EnumValue constant ? constant(constant, elements) : value;
            if (name instanceof String text && !text.isEmpty()) {
                return text;
            }
        }
        return null;
    }

    private static @Nullable Object constant(EnumValue named, Elements elements) {
        TypeElement type = elements.getTypeElement(named.type());
        if (type != null) {
            for (VariableElement field : ElementFilter.fieldsIn(elements.getAllMembers(type))) {
                if (field.getSimpleName().contentEquals(named.constant())) {
                    return field.getConstantValue();
                }
            }
        }
        return null;
    }
}
