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

import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the constructor of a TypeScript class is to Java beyond its parameters: the other constructors its overload
 * signatures stand for, and the values the configuration need not have.
 */
final class TypeScriptConstructors {

    private static final String CREATOR = "io.micronaut.core.annotation.Creator";
    // the annotations of a class the configuration is bound to, of a default, and of a parameter that is no property
    private static final Set<String> CONFIGURATION = Set.of("io.micronaut.context.annotation.ConfigurationProperties", "io.micronaut.context.annotation.EachProperty");
    private static final String BINDABLE = "io.micronaut.core.bind.annotation.Bindable";
    private static final String PARAMETER = "io.micronaut.context.annotation.Parameter";

    private TypeScriptConstructors() {
    }

    /**
     * The other Java constructors of a class, from the overload signatures of its constructor. TypeScript allows
     * one constructor body, and an overload signature that leaves out parameters at the end of it is the form
     * TypeScript gives a second constructor: each such signature is one to Java, with the parameters of the body
     * it keeps, and the body supplies what it leaves out. The constructor with every parameter is the one Micronaut
     * creates an object with, which Java marks with {@code @Creator} where there are several.
     *
     * @param constructor The constructor of the body
     * @param counts How many parameters its overload signatures have
     * @param others Where the other constructors are added, one for each number of parameters
     * @return The constructor of the body, with {@code @Creator} if there are others
     */
    static Method withOthers(Method constructor, Set<Integer> counts, List<Method> others) {
        for (int count : counts) {
            if (count < constructor.parameters().size()) {
                // what the body throws, the constructor that goes on to it throws too
                others.add(new Method(constructor.name(), false, false, List.of(), List.copyOf(constructor.parameters().subList(0, count)),
                    constructor.returnType(), List.of(), false, null, constructor.thrown()));
            }
        }
        others.sort(Comparator.comparingInt(other -> other.parameters().size()));
        if (others.isEmpty() || constructor.annotations().stream().anyMatch(annotation -> annotation.name().equals(CREATOR))) {
            return constructor;
        }
        List<Annotation> annotations = new ArrayList<>(constructor.annotations());
        annotations.add(new Annotation(CREATOR, Map.of()));
        return new Method(constructor.name(), constructor.isStatic(), constructor.isAbstract(), constructor.typeParameters(), constructor.parameters(),
            constructor.returnType(), List.copyOf(annotations), constructor.isProtected(), constructor.property(), constructor.thrown());
    }

    /**
     * What a parameter of the constructor of a configuration class starts as is the value of its property where the
     * configuration has none, which a Java class says with {@code @Bindable}.
     *
     * @param constructor The constructor
     * @param ofClass The annotations of its class
     * @param defaults What its parameters start as, by their names, where that is a literal
     * @return The constructor, with {@code @Bindable} on the parameters that have a default
     */
    static Method withDefaults(Method constructor, List<Annotation> ofClass, Map<String, Object> defaults) {
        if (ofClass.stream().noneMatch(annotation -> CONFIGURATION.contains(annotation.name()))) {
            return constructor;
        }
        List<Parameter> parameters = new ArrayList<>();
        for (Parameter parameter : constructor.parameters()) {
            Object value = defaults.get(parameter.name());
            if (value == null || value instanceof ClassValue
                || parameter.annotations().stream().anyMatch(annotation -> annotation.name().equals(BINDABLE) || annotation.name().equals(PARAMETER))) {
                parameters.add(parameter);
                continue;
            }
            List<Annotation> annotations = new ArrayList<>(parameter.annotations());
            annotations.add(new Annotation(BINDABLE, Map.of("defaultValue", String.valueOf(value))));
            parameters.add(parameter.with(parameter.type(), annotations));
        }
        return new Method(constructor.name(), constructor.isStatic(), constructor.isAbstract(), constructor.typeParameters(), parameters,
            constructor.returnType(), constructor.annotations(), constructor.isProtected(), constructor.property(), constructor.thrown());
    }
}
