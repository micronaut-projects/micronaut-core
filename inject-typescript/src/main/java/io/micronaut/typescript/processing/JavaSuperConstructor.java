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
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.SuperArgument;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The constructor of the Java class a TypeScript class extends, and what it is called with.
 *
 * <p>The Java object of such a class is created before the constructor of the TypeScript class runs, since Micronaut
 * creates it and the JavaScript object of each event loop follows. What the TypeScript constructor passes to
 * {@code super()} therefore has to be known without running it: a parameter of the constructor handed on, or a
 * literal. The Java type the build writes passes the same on to the Java constructor, which is chosen here by how
 * many arguments there are and what they are. A class between the two, written in TypeScript, hands on what the
 * class that extends it passes to it.</p>
 */
@Internal
final class JavaSuperConstructor {

    private static final String THE_JAVA_CLASS = "the Java class [";
    private static final Set<String> NUMBERS = Set.of("byte", "short", "int", "long", "float", "double", "java.lang.Byte", "java.lang.Short",
        "java.lang.Integer", "java.lang.Long", "java.lang.Float", "java.lang.Double", "java.lang.Number");

    private JavaSuperConstructor() {
    }

    /**
     * @param element A class of the sources
     * @param environment The environment
     * @return The constructor of the Java class it extends, itself or through classes of the sources, with the
     *     arguments in terms of the parameters of the constructor of this class; or null if it extends no Java class
     */
    static @Nullable Resolution of(TypeScriptClassElement element, TypeScriptProcessingEnvironment environment) {
        Type type = element.getNativeType();
        ClassElement base = element.directJavaBase();
        if (base != null) {
            List<SuperArgument> passed = type.constructor() == null ? List.of() : passed(type, environment);
            for (SuperArgument argument : passed) {
                if (argument.kind() == SuperArgument.Kind.OTHER) {
                    return Resolution.problem(computed(base, argument));
                }
            }
            Map<String, ClassElement> own = parameterTypes(element);
            List<MethodElement> accepting = new ArrayList<>();
            List<String> offered = new ArrayList<>();
            for (ConstructorElement constructor : JavaObjectMethods.members(base, ElementQuery.CONSTRUCTORS)) {
                if (!constructor.isPublic() && !constructor.isProtected()) {
                    continue;
                }
                offered.add(describe(constructor));
                if (accepts(constructor, passed, own)) {
                    accepting.add(constructor);
                }
            }
            if (accepting.size() == 1) {
                return new Resolution(accepting.get(0), passed, null);
            }
            String called = "super(" + String.join(", ", passed.stream().map(SuperArgument::text).toList()) + ")";
            if (accepting.isEmpty()) {
                return Resolution.problem(THE_JAVA_CLASS + base.getName() + "]: no public or protected constructor of it takes what " + called
                    + " passes. Its constructors are " + offered);
            }
            return Resolution.problem(THE_JAVA_CLASS + base.getName() + "]: " + called + " fits more than one of its constructors, "
                + accepting.stream().map(JavaSuperConstructor::describe).toList());
        }
        if (!(element.getSuperType().orElse(null) instanceof TypeScriptClassElement parent)) {
            return null;
        }
        Resolution above = of(parent, environment);
        if (above == null || above.constructor() == null) {
            // the class it extends has been told what is wrong, and is treated as one that extends no Java class
            return null;
        }
        if (type.constructor() == null) {
            // the constructor of the class it extends is its own, with the same parameters
            return above;
        }
        List<SuperArgument> passed = passed(type, environment);
        Method parentConstructor = TypeScriptModel.constructor(parent.getNativeType(), environment.types());
        List<Parameter> parentParameters = parentConstructor == null ? List.of() : parentConstructor.parameters();
        List<SuperArgument> handedOn = new ArrayList<>();
        for (SuperArgument argument : above.arguments()) {
            if (argument.kind() != SuperArgument.Kind.PARAMETER) {
                handedOn.add(argument);
                continue;
            }
            int index = -1;
            for (int i = 0; i < parentParameters.size(); i++) {
                if (parentParameters.get(i).name().equals(argument.text())) {
                    index = i;
                }
            }
            // an argument that is left out is undefined, which is null to Java
            SuperArgument given = index >= 0 && index < passed.size() ? passed.get(index) : new SuperArgument(SuperArgument.Kind.NULL, "undefined");
            if (given.kind() == SuperArgument.Kind.OTHER) {
                ClassElement javaBase = element.javaBase();
                return new Resolution(above.constructor(), List.of(), computed(javaBase != null ? javaBase : parent, given));
            }
            handedOn.add(given);
        }
        return new Resolution(above.constructor(), handedOn, null);
    }

    private static List<SuperArgument> passed(Type type, TypeScriptProcessingEnvironment environment) {
        List<SuperArgument> passed = environment.superArguments(type.qualifiedName());
        return passed == null ? List.of() : passed;
    }

    private static String computed(ClassElement base, SuperArgument argument) {
        return THE_JAVA_CLASS + base.getName() + "] and pass [" + argument.text() + "] on to its constructor: the Java object is created before the "
            + "constructor of the TypeScript class runs, so what super() is passed has to be a parameter of the constructor or a literal";
    }

    /**
     * @param element A class of the sources
     * @return The types of the parameters of the constructor that creates an object of it, by their names
     */
    static Map<String, ClassElement> parameterTypes(TypeScriptClassElement element) {
        Map<String, ClassElement> types = new LinkedHashMap<>();
        element.getPrimaryConstructor().ifPresent(constructor -> {
            for (ParameterElement parameter : constructor.getParameters()) {
                types.put(parameter.getName(), parameter.getType());
            }
        });
        return types;
    }

    private static boolean accepts(MethodElement constructor, List<SuperArgument> passed, Map<String, ClassElement> own) {
        ParameterElement[] parameters = constructor.getParameters();
        if (parameters.length != passed.size()) {
            return false;
        }
        for (int i = 0; i < parameters.length; i++) {
            ClassElement declared = parameters[i].getType();
            String name = declared.getName();
            boolean plain = declared.getArrayDimensions() == 0;
            boolean anything = plain && name.equals(Object.class.getName());
            SuperArgument argument = passed.get(i);
            boolean fits = switch (argument.kind()) {
                case STRING -> plain && (anything || Set.of("java.lang.String", "java.lang.CharSequence").contains(name));
                case NUMBER -> plain && (anything || NUMBERS.contains(name));
                case BOOLEAN -> plain && (anything || name.equals("boolean") || name.equals("java.lang.Boolean"));
                case NULL -> !declared.isPrimitive() || !plain;
                case PARAMETER -> {
                    ClassElement given = own.get(argument.text());
                    yield given != null && (anything || isNumber(given) && isNumber(declared)
                        || given.getArrayDimensions() == declared.getArrayDimensions() && given.isAssignable(name));
                }
                case OTHER -> false;
            };
            if (!fits) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param type A type
     * @return Whether it is one of the types of Java that a number of TypeScript stands for
     */
    static boolean isNumber(ClassElement type) {
        return type.getArrayDimensions() == 0 && NUMBERS.contains(type.getName());
    }

    private static String describe(MethodElement constructor) {
        List<String> types = new ArrayList<>();
        for (ParameterElement parameter : constructor.getParameters()) {
            types.add(parameter.getType().getSimpleName());
        }
        return "(" + String.join(", ", types) + ")";
    }

    /**
     * What was found for a class.
     *
     * @param constructor The constructor of the Java class, or null if none can be called
     * @param arguments What it is called with, in terms of the parameters of the constructor of the class
     * @param problem Why the class cannot extend the Java class, after the words "cannot extend", or null
     */
    record Resolution(@Nullable MethodElement constructor, List<SuperArgument> arguments, @Nullable String problem) {

        static Resolution problem(String problem) {
            return new Resolution(null, List.of(), problem);
        }
    }
}
