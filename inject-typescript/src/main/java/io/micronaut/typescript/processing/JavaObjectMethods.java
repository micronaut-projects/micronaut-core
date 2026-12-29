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

import io.micronaut.annotation.processing.PostponeToNextRoundException;
import io.micronaut.annotation.processing.visitor.JavaClassElement;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Picks the methods of a Java type that TypeScript does not call as they are: the build writes the call of each into
 * the type it generates, and the run time answers through it.
 */
@Internal
final class JavaObjectMethods {

    private static final String BLOCKING = "io.micronaut.core.annotation.Blocking";
    private static final String NON_BLOCKING = "io.micronaut.core.annotation.NonBlocking";
    private static final String SINGLE_RESULT = "io.micronaut.core.async.annotation.SingleResult";
    private static final String PUBLISHER = "org.reactivestreams.Publisher";
    private static final String ARGUMENT = "io.micronaut.core.type.Argument";

    private JavaObjectMethods() {
    }

    /**
     * Asks a type for its members as {@link ClassElement#getEnclosedElements} does, but leaves out those of a Java type
     * whose signature mentions a type that is not on the class path. A library may keep a dependency to itself and
     * name its types in private members. Java compiles against such a class, and nothing can call those members.
     *
     * @param type A type
     * @param query What to ask for
     * @param <T> The type of the members
     * @return The members
     */
    static <T extends Element> List<T> members(ClassElement type, ElementQuery<T> query) {
        ClassElement declared = type;
        while (declared instanceof TypeUseClassElement use) {
            declared = use.delegate();
        }
        return declared instanceof JavaClassElement java ? java.getResolvedEnclosedElements(query) : type.getEnclosedElements(query);
    }

    /**
     * @param type An interface
     * @return Its abstract methods, or none where one of them mentions a type that is not on the class path: without
     *     that one an interface of two methods would look like a functional interface
     */
    static List<MethodElement> abstractMethods(ClassElement type) {
        try {
            return type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAbstract());
        } catch (PostponeToNextRoundException e) {
            return List.of();
        }
    }

    /**
     * @param type A Java type
     * @return Its methods that block: annotated so, or declared by a type that is, where the method does not say it
     *     does not block. A TypeScript class awaits them, and the run time calls them off the event loop.
     */
    static List<MethodElement> blocking(ClassElement type) {
        if (isNoJavaObject(type)) {
            return List.of();
        }
        boolean blockingType = type.hasStereotype(BLOCKING);
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : members(type, ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && (blockingType || method.hasStereotype(BLOCKING) || method.getDeclaringType().hasStereotype(BLOCKING))
                && !method.hasDeclaredStereotype(NON_BLOCKING) && !overridesPlainMethod(method)) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * @param type A Java type
     * @param blocking Methods that block, of this type or of another that an object has as well
     * @return Its methods that have the name of one of those and do not block. A call of such a name is answered with
     *     a promise or at once by the method it goes to, so the run time has to know all of them.
     */
    static List<MethodElement> besideBlocking(ClassElement type, List<MethodElement> blocking) {
        if (blocking.isEmpty() || isNoJavaObject(type)) {
            return List.of();
        }
        Set<String> names = new HashSet<>();
        blocking.forEach(method -> names.add(method.getName()));
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : members(type, ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && names.contains(method.getName()) && !blocking.contains(method)) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * @param type A Java type
     * @return Its methods with a parameter that holds numbers of another type than the one a whole number of
     *     JavaScript becomes by itself, or constants of an enum of TypeScript
     */
    static List<MethodElement> givenNumbers(ClassElement type) {
        if (isNoJavaObject(type) || TypeScriptStubGenerator.isContainer(type)) {
            return List.of();
        }
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : members(type, ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && Arrays.stream(method.getParameters()).anyMatch(parameter -> TypeScriptStubConversions.holdsDeclared(parameter.getGenericType(), 0))) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * @param type A Java type
     * @return Its methods that return a publisher and are marked as giving one result. The type of the publisher
     *     does not say so, as that of a {@code Mono} does, so TypeScript is told: it awaits what they return.
     */
    static List<MethodElement> single(ClassElement type) {
        if (isNoJavaObject(type)) {
            return List.of();
        }
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : members(type, ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && method.hasStereotype(SINGLE_RESULT) && method.booleanValue(SINGLE_RESULT).orElse(true)
                && method.getReturnType().getName().equals(PUBLISHER)) {
                methods.add(method);
            }
        }
        return methods;
    }

    /**
     * @param method A method of a Java type, with the type arguments the type is named with
     * @param isContainer Whether a type only holds other values, as a collection or an optional does
     * @return Whether it returns an object of the application that only the call names: a bean by its class, as
     *     {@code getBean(Vehicle)} does through a type variable of its own, or what the object is declared to
     *     hold, as a provider of a bean. Java has the Java object of such a bean, and TypeScript is to be given the
     *     object its event loop has.
     */
    static boolean returnsObject(MethodElement method, Predicate<ClassElement> isContainer) {
        ClassElement returned = method.getGenericReturnType();
        if (returned.isArray()) {
            return false;
        }
        if (isContainer.test(returned)) {
            // what a container holds: the value of a map, and not its key
            List<ClassElement> held = new ArrayList<>(returned.getTypeArguments().values());
            returned = held.isEmpty() ? null : held.get(returned.isAssignable(java.util.Map.class) ? held.size() - 1 : 0);
        }
        if (returned instanceof TypeScriptClassElement) {
            return true;
        }
        if (returned instanceof GenericPlaceholderElement placeholder) {
            for (GenericPlaceholderElement declared : method.getDeclaredTypeVariables()) {
                if (declared.getVariableName().equals(placeholder.getVariableName())) {
                    // the call names the type by a class, as getBean(Vehicle) or findBean(Argument.of(Vehicle))
                    for (ParameterElement parameter : method.getParameters()) {
                        String name = parameter.getType().getName();
                        if (name.equals(Class.class.getName()) || name.equals(ARGUMENT)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /**
     * @param type A Java type that TypeScript is given a view of
     * @return The names of the type and of every public type it extends or implements. A view that TypeScript
     *     hands to a Java method is the Java object again where the method declares one of them.
     */
    static Set<String> withSupertypes(ClassElement type) {
        Set<String> names = new LinkedHashSet<>();
        collect(type, names, 0);
        return names;
    }

    private static void collect(ClassElement type, Set<String> names, int depth) {
        if (depth > 32 || type.getName().equals(Object.class.getName()) || !type.isPublic() || !names.add(type.getName())) {
            return;
        }
        type.getSuperType().ifPresent(extended -> collect(extended, names, depth + 1));
        type.getInterfaces().forEach(implemented -> collect(implemented, names, depth + 1));
    }

    /**
     * @param type A Java type
     * @param isContainer Whether a type only holds other values
     * @param called The names of the methods TypeScript already calls through a view of the object
     * @return One method for each other name that has a method which {@link #returnsObject returns an object of the
     *     application}. The engine calls a method of such a name as it calls any, and the view of the object gives
     *     TypeScript the object of its loop for the Java object that comes back.
     */
    static List<MethodElement> returningObjects(ClassElement type, Predicate<ClassElement> isContainer, Set<String> called) {
        // a type of the JDK hands out no bean: a string has a method that returns what a function gives it
        if (isNoJavaObject(type) || type.getName().startsWith("java.") || type.getName().startsWith("javax.")) {
            return List.of();
        }
        Set<String> names = new HashSet<>(called);
        List<MethodElement> methods = new ArrayList<>();
        for (MethodElement method : members(type, ElementQuery.ALL_METHODS.onlyInstance())) {
            if (method.isPublic() && !names.contains(method.getName()) && returnsObject(method, isContainer)) {
                names.add(method.getName());
                methods.add(method);
            }
        }
        return methods;
    }

    private static boolean isNoJavaObject(ClassElement type) {
        return type instanceof TypeScriptClassElement || type instanceof GenericPlaceholderElement || type.isPrimitive() || type.isArray();
    }

    // A method that overrides one that does not block is declared to TypeScript with the return type it overrides, so
    // it is called as it is
    private static boolean overridesPlainMethod(MethodElement method) {
        for (MethodElement overridden : method.getOverriddenMethods()) {
            if (!overridden.hasStereotype(BLOCKING) && !overridden.getDeclaringType().hasStereotype(BLOCKING)) {
                return true;
            }
        }
        return false;
    }
}
