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
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Gives a method that implements or overrides a method of another type of the sources a signature that does so in Java
 * as well. TypeScript is content with less than Java: a method may declare an {@code int} where the interface declares
 * a type variable or a {@code number}, may take fewer parameters, or more that are optional, and may take a wider type.
 * The Java method has the types of the method it overrides where its own would not override it.
 */
@Internal
final class TypeScriptOverrides {

    private final Map<String, Type> types;
    private final Map<String, String> boxed;
    private final Predicate<Type> writtenAsInterface;
    private final Set<String> done = new HashSet<>();

    private TypeScriptOverrides(Map<String, Type> types, Map<String, String> boxed, Predicate<Type> writtenAsInterface) {
        this.types = types;
        this.boxed = boxed;
        this.writtenAsInterface = writtenAsInterface;
    }

    /**
     * @param types The types of the sources by their qualified names, in which a type whose methods change is replaced
     * @param boxed The names of the Java types of the primitives
     * @param writtenAsInterface Whether the Java type of a class is an interface
     */
    static void apply(Map<String, Type> types, Map<String, String> boxed, Predicate<Type> writtenAsInterface) {
        TypeScriptOverrides overrides = new TypeScriptOverrides(types, boxed, writtenAsInterface);
        List.copyOf(types.keySet()).forEach(overrides::apply);
    }

    private void apply(String name) {
        Type type = types.get(name);
        if (type == null || type.isAnnotation() || !done.add(name)) {
            return;
        }
        // what a method overrides is decided first
        supertypes(type).forEach(supertype -> apply(supertype.name()));
        Set<String> variables = names(type.typeParameters());
        List<Method> methods = new ArrayList<>();
        List<Method> added = new ArrayList<>();
        for (Method method : type.methods()) {
            List<Method> declared = new ArrayList<>();
            if (!method.isStatic() && !method.isProtected()) {
                collect(type, Map.of(), method.name(), declared, new HashSet<>());
            }
            methods.add(overriding(type, method, declared, variables, added));
        }
        methods.addAll(added);
        if (!methods.equals(type.methods())) {
            types.put(name, new Type(type.packageName(), type.name(), type.kind(), type.typeParameters(), type.superclass(), type.interfaces(),
                type.annotations(), type.constructor(), methods, type.enumConstants(), type.memberDefaults(), type.exportName(), type.fields(), type.otherConstructors()));
        }
    }

    private static List<TypeReference> supertypes(Type type) {
        List<TypeReference> supertypes = new ArrayList<>();
        if (type.superclass() != null) {
            supertypes.add(type.superclass());
        }
        supertypes.addAll(type.interfaces());
        return supertypes;
    }

    // The methods of a name that the supertypes of a type declare, the nearest first, with what the type says the type
    // variables of their types stand for
    private void collect(Type type, Map<String, TypeReference> arguments, String name, List<Method> found, Set<String> visited) {
        for (TypeReference reference : supertypes(type)) {
            Type declared = types.get(reference.name());
            // a class that is named in an implements clause only contributes its shape, unless it is an interface to Java
            if (declared == null || declared.isClass() && reference != type.superclass() && !writtenAsInterface.test(declared) || !visited.add(declared.qualifiedName())) {
                continue;
            }
            Map<String, TypeReference> ofDeclared = new HashMap<>();
            for (int i = 0; i < declared.typeParameters().size() && i < reference.arguments().size(); i++) {
                ofDeclared.put(declared.typeParameters().get(i).name(), bound(reference.arguments().get(i), arguments, Set.of()));
            }
            for (Method method : declared.methods()) {
                if (method.name().equals(name) && !method.isStatic() && !method.isProtected()) {
                    Set<String> own = names(method.typeParameters());
                    List<Parameter> parameters = new ArrayList<>();
                    method.parameters().forEach(parameter -> parameters.add(new Parameter(parameter.name(), bound(parameter.type(), ofDeclared, own), List.of())));
                    found.add(new Method(name, false, method.isAbstract(), method.typeParameters(), parameters, bound(method.returnType(), ofDeclared, own), List.of()));
                }
            }
            collect(declared, ofDeclared, name, found, visited);
        }
    }

    private Method overriding(Type type, Method method, List<Method> declared, Set<String> variables, List<Method> added) {
        Method overridden = null;
        for (Method candidate : declared) {
            if (candidate.parameters().size() == method.parameters().size()) {
                overridden = candidate;
                break;
            }
        }
        if (overridden == null) {
            if (declared.isEmpty()) {
                return method;
            }
            overridden = declared.get(0);
            if (overridden.parameters().size() < method.parameters().size()) {
                // the parameters beyond those declared are optional: Java has a method that leaves them out too
                Method fewer = new Method(method.name(), false, method.isAbstract(), method.typeParameters(),
                    method.parameters().subList(0, overridden.parameters().size()).stream().map(parameter -> new Parameter(parameter.name(), parameter.type(), List.of())).toList(),
                    method.returnType(), List.of(), false, method.property(), method.thrown());
                boolean written = type.methods().stream().anyMatch(other -> other.name().equals(fewer.name()) && other.parameters().size() == fewer.parameters().size());
                if (!written) {
                    added.add(withTypes(fewer, overridden, variables));
                }
                return method;
            }
        }
        return withTypes(method, overridden, variables);
    }

    private Method withTypes(Method method, Method overridden, Set<String> variables) {
        List<Parameter> parameters = new ArrayList<>();
        for (int i = 0; i < overridden.parameters().size(); i++) {
            Parameter declared = overridden.parameters().get(i);
            if (i >= method.parameters().size()) {
                // a method may leave out what it has no use for
                String name = declared.name();
                parameters.add(parameters.stream().noneMatch(parameter -> parameter.name().equals(name)) ? declared : new Parameter(name + i, declared.type(), List.of()));
                continue;
            }
            Parameter own = method.parameters().get(i);
            boolean same = isSame(own.type(), declared.type()) || !isKnown(declared.type(), variables);
            parameters.add(same ? own : own.with(declared.type(), own.annotations()));
        }
        TypeReference own = method.returnType();
        TypeReference declared = overridden.returnType();
        boolean narrower = !boxed.containsKey(javaName(own)) && !boxed.containsKey(javaName(declared))
            && !own.name().equals(declared.name()) && !own.name().equals(TypeReference.OBJECT.name());
        TypeReference returned = narrower || isSame(own, declared) || !isKnown(declared, variables) ? own : declared;
        return new Method(method.name(), false, method.isAbstract(), method.typeParameters(), parameters, returned, method.annotations(),
            method.isProtected(), method.property(), method.thrown());
    }

    // Whether two types are one to Java, whether or not a value may be null
    private boolean isSame(TypeReference one, TypeReference other) {
        if (!javaName(one).equals(javaName(other)) || one.arguments().size() != other.arguments().size()) {
            return false;
        }
        for (int i = 0; i < one.arguments().size(); i++) {
            TypeReference first = one.arguments().get(i);
            TypeReference second = other.arguments().get(i);
            if (!isSame(boxed(first), boxed(second))) {
                return false;
            }
        }
        return true;
    }

    // Whether a type means the same in the type that overrides: it names no type variable but those of that type
    private static boolean isKnown(TypeReference type, Set<String> variables) {
        return (!type.typeVariable() || variables.contains(type.name())) && type.arguments().stream().allMatch(argument -> isKnown(argument, variables));
    }

    private String javaName(TypeReference type) {
        return type.nullable() ? boxed(type).name() : type.name();
    }

    private TypeReference boxed(TypeReference type) {
        String wrapper = boxed.get(type.name());
        return wrapper == null ? type : new TypeReference(wrapper, List.of(), false, type.nullable());
    }

    // A type with its type variables replaced by what they stand for, which is never a primitive
    private TypeReference bound(TypeReference type, Map<String, TypeReference> arguments, Set<String> own) {
        if (type.typeVariable()) {
            @Nullable TypeReference argument = own.contains(type.name()) ? null : arguments.get(type.name());
            return argument == null ? type : type.nullable() ? boxed(argument).asNullable() : boxed(argument);
        }
        if (type.arguments().isEmpty()) {
            return type;
        }
        List<TypeReference> replaced = new ArrayList<>();
        type.arguments().forEach(argument -> replaced.add(bound(argument, arguments, own)));
        return type.withArguments(replaced);
    }

    private static Set<String> names(List<TypeParameter> parameters) {
        Set<String> names = new HashSet<>();
        parameters.forEach(parameter -> names.add(parameter.name()));
        return names;
    }
}
