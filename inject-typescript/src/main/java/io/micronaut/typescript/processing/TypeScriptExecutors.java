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
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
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
import java.util.function.Predicate;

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
     * Keeps what JUnit calls of a test in one JavaScript context: the first event loop, or a worker context of the
     * executor the test is marked to run on. A test has one object, so where only some of its methods are marked,
     * all of them run in that worker.
     *
     * @param bean What creates the run-time object of the test, or of its static methods
     * @param beanType The type of the run-time object
     * @param declared The class of the test
     * @param types The classes of the compilation by their Java names, for the methods the class inherits
     * @param elements The Java types of the compilation, for a name that is a constant of one
     * @param testMethods Whether JUnit calls a method
     * @return The expression
     */
    static ExpressionDef test(ExpressionDef bean, ClassTypeDef beanType, @Nullable Type declared, Map<String, Type> types, Elements elements,
                              Predicate<Method> testMethods) {
        String executor = declared == null ? null : executor(declared.annotations(), types, elements);
        if (executor == null) {
            executor = methods(declared, types, elements).keySet().stream().findFirst().orElse(null);
        }
        if (executor == null) {
            executor = ofStaticTestMethods(declared, types, elements, testMethods);
        }
        return executor == null ? bean.invoke("onOneLoop", beanType) : bean.invoke("onOneWorker", beanType, ExpressionDef.constant(executor));
    }

    // The executor that a static method JUnit calls is marked with, such as one that runs before all tests
    private static @Nullable String ofStaticTestMethods(@Nullable Type declared, Map<String, Type> types, Elements elements,
                                                        Predicate<Method> testMethods) {
        Set<String> visited = new HashSet<>();
        Type current = declared;
        while (current != null && visited.add(current.packageName() + "." + current.name())) {
            for (Method method : current.methods()) {
                String executor = method.isStatic() && testMethods.test(method) ? executor(method.annotations(), types, elements) : null;
                if (executor != null) {
                    return executor;
                }
            }
            current = current.superclass() == null ? null : types.get(current.superclass().name());
        }
        return null;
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
        String ofClass = executor(declared.annotations(), types, elements);
        Set<String> seen = new HashSet<>();
        Set<String> visited = new HashSet<>();
        Type current = declared;
        while (current != null && visited.add(current.packageName() + "." + current.name())) {
            for (Method method : current.methods()) {
                // the method of the most derived class is the one that runs
                if (method.isStatic() || method.property() != null || !seen.add(method.name())) {
                    continue;
                }
                // a method that overrides one marked so is marked too, as Java inherits the annotations of a method
                String ofMethod = executor(method.annotations(), types, elements);
                if (ofMethod == null) {
                    ofMethod = overriddenExecutor(current, method.name(), types, elements, new HashSet<>());
                }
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
            // a method the generated type can call: a public one
            if (owner != null && !JavaObjectMethods.members(owner, ElementQuery.ALL_METHODS.onlyStatic().named(call.method())
                .filter(method -> method.isPublic() && method.getParameters().length == 0 && method.getReturnType().isAssignable(type))).isEmpty()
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

    // The executor a method that the type extends or implements is marked with, where one of that name is
    private static @Nullable String overriddenExecutor(Type type, String method, Map<String, Type> types, Elements elements, Set<String> visited) {
        List<TypeReference> supertypes = new ArrayList<>(type.interfaces());
        if (type.superclass() != null) {
            supertypes.add(0, type.superclass());
        }
        for (TypeReference supertype : supertypes) {
            Type declared = types.get(supertype.name());
            if (declared == null || !visited.add(supertype.name())) {
                continue;
            }
            for (Method candidate : declared.methods()) {
                String executor = candidate.name().equals(method) && !candidate.isStatic() ? executor(candidate.annotations(), types, elements) : null;
                if (executor != null) {
                    return executor;
                }
            }
            String executor = overriddenExecutor(declared, method, types, elements, visited);
            if (executor != null) {
                return executor;
            }
        }
        return null;
    }

    private static @Nullable String executor(List<Annotation> annotations, Map<String, Type> types, Elements elements) {
        for (Annotation annotation : annotations) {
            if (!annotation.name().equals(EXECUTE_ON)) {
                // an annotation that carries it, as a stereotype does
                String carried = stereotypeExecutor(annotation.name(), types, elements, new HashSet<>());
                if (carried != null) {
                    return carried;
                }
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

    // The executor an annotation type is marked with, itself or through the annotations it carries
    private static @Nullable String stereotypeExecutor(String annotationName, Map<String, Type> types, Elements elements, Set<String> visited) {
        if (!visited.add(annotationName) || annotationName.startsWith("java.lang.")) {
            return null;
        }
        Type declared = types.get(annotationName);
        if (declared != null) {
            for (Annotation carried : declared.annotations()) {
                String executor = carried.name().equals(EXECUTE_ON) ? executor(List.of(carried), types, elements)
                    : stereotypeExecutor(carried.name(), types, elements, visited);
                if (executor != null) {
                    return executor;
                }
            }
            return null;
        }
        TypeElement java = elements.getTypeElement(annotationName.replace('$', '.'));
        if (java == null) {
            return null;
        }
        for (javax.lang.model.element.AnnotationMirror carried : java.getAnnotationMirrors()) {
            String name = ((TypeElement) carried.getAnnotationType().asElement()).getQualifiedName().toString();
            if (name.equals(EXECUTE_ON)) {
                for (Map.Entry<? extends javax.lang.model.element.ExecutableElement, ? extends javax.lang.model.element.AnnotationValue> member
                    : carried.getElementValues().entrySet()) {
                    if (member.getKey().getSimpleName().contentEquals(VALUE) && member.getValue().getValue() instanceof String text && !text.isEmpty()) {
                        return text;
                    }
                }
            } else {
                String executor = stereotypeExecutor(name, types, elements, visited);
                if (executor != null) {
                    return executor;
                }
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
