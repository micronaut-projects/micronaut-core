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
import io.micronaut.typescript.compiler.TypeScriptModel;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.ClassValue;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the interfaces and aliases of object types that are data by their shape, and synthesizes their models with
 * inherited properties and a constructor that takes every property. Also discovers named string-literal union aliases
 * that become enums to Java.
 */
@Internal
final class TypeScriptShapeResolver {

    private TypeScriptShapeResolver() {
    }

    /**
     * Finds the interfaces and the aliases of object types that are data by their shape: they declare properties and
     * no method, and a signature the build sees names them, of a class, of an interface with methods, or of another
     * such shape. A type argument of what a class extends or implements names them too, and the bound of a type
     * variable, since Java has to have a type there. A shape cannot carry a decorator, so there is nothing else to
     * go by. The signatures of the sources compiled before count as those of the sources do. The model of each is
     * replaced by one that has the properties of the interfaces it extends as its own, and a constructor that takes
     * every property: its Java type is written as that of a data class, and an object of it in JavaScript is a plain
     * object.
     *
     * @param types All types of the compilation, updated in place for resolved shapes
     * @param shapes Collects the qualified names of interfaces and object type aliases that are data by their shape
     * @param propertiesOnly Collects the qualified names of interfaces and object type aliases with only properties
     * @param unions Collects the qualified names of string-literal union aliases named by a signature
     */
    static void resolve(Map<String, Type> types, Set<String> shapes, Set<String> propertiesOnly, Set<String> unions) {
        Map<String, List<Field>> candidates = new LinkedHashMap<>();
        for (Type type : List.copyOf(types.values())) {
            List<Field> properties = shapeProperties(type, types, new HashSet<>());
            if (properties != null && !properties.isEmpty()) {
                candidates.put(type.qualifiedName(), properties);
                propertiesOnly.add(type.qualifiedName());
            }
        }
        Deque<String> named = new ArrayDeque<>();
        for (Type type : types.values()) {
            if (candidates.containsKey(type.qualifiedName())) {
                continue;
            }
            if (type.isAnnotation()) {
                // a member of a union that has a name is of the Java enum, as a member of an enum is
                type.methods().forEach(member -> names(member.returnType(), named));
                continue;
            }
            Method constructor = type.constructor();
            if (constructor != null) {
                constructor.parameters().forEach(parameter -> names(parameter.type(), named));
            }
            // What a class or an interface extends or implements has the shape it names and is no value of it. What
            // it passes as a type argument, and what bounds a type variable, is a type Java has to have.
            if (type.superclass() != null) {
                type.superclass().arguments().forEach(argument -> names(argument, named));
            }
            type.interfaces().forEach(extended -> extended.arguments().forEach(argument -> names(argument, named)));
            type.typeParameters().forEach(parameter -> bounds(parameter, named));
            for (Method method : type.methods()) {
                names(method.returnType(), named);
                for (Parameter parameter : method.parameters()) {
                    names(parameter.type(), named);
                    // what the schema that checks a parameter takes is what a caller sends: Java has a type for it,
                    // which the annotation of the parameter names
                    for (Annotation annotation : parameter.annotations()) {
                        if (annotation.name().equals(TypeScriptModel.CHECKED)
                            && annotation.members().get("input") instanceof ClassValue input) {
                            named.add(input.name());
                        }
                    }
                }
                method.typeParameters().forEach(parameter -> bounds(parameter, named));
            }
            type.fields().forEach(field -> names(field.type(), named));
        }
        while (!named.isEmpty()) {
            String name = named.poll();
            List<Field> properties = candidates.get(name);
            if (properties != null && shapes.add(name)) {
                // what a shape holds is data with it
                properties.forEach(property -> names(property.type(), named));
            }
            Type union = properties == null ? types.get(name) : null;
            if (union != null && union.kind() == TypeKind.UNION) {
                unions.add(name);
            }
        }
        for (String name : shapes) {
            Type shape = types.get(name);
            List<Field> properties = candidates.get(name);
            if (shape == null || properties == null) {
                continue;
            }
            List<Parameter> parameters = new ArrayList<>();
            properties.forEach(property -> parameters.add(new Parameter(property.name(), property.type(), List.of())));
            Method constructor = new Method("constructor", false, false, List.of(), parameters, TypeReference.VOID, List.of());
            types.put(name, new Type(shape.packageName(), shape.name(), shape.kind(), shape.typeParameters(), null, List.of(), shape.annotations(), constructor,
                List.of(), List.of(), Map.of(), shape.exportName(), properties));
        }
    }

    // The properties of an interface that has nothing but properties, those of the interfaces it extends first, or
    // null if it is no such interface
    private static @Nullable List<Field> shapeProperties(Type type, Map<String, Type> types, Set<String> visiting) {
        if (type.kind() != TypeKind.INTERFACE || !type.methods().isEmpty() || !visiting.add(type.qualifiedName())) {
            return null;
        }
        Map<String, Field> properties = new LinkedHashMap<>();
        for (TypeReference extended : type.interfaces()) {
            Type parent = types.get(extended.name());
            List<Field> inherited = parent == null ? null : shapeProperties(parent, types, visiting);
            if (parent == null || inherited == null) {
                return null;
            }
            // what the type variables of the interface it extends stand for here: Page<Book> has a list of books
            Map<String, TypeReference> arguments = new HashMap<>();
            for (int i = 0; i < parent.typeParameters().size() && i < extended.arguments().size(); i++) {
                arguments.put(parent.typeParameters().get(i).name(), extended.arguments().get(i));
            }
            for (Field property : inherited) {
                properties.put(property.name(), arguments.isEmpty() ? property
                    : new Field(property.name(), bound(property.type(), arguments), property.isStatic(), property.readonly(), property.isPublic(),
                        property.reassigned(), property.parameter(), property.annotations()));
            }
        }
        for (Field property : type.fields()) {
            if (!SourceVersion.isIdentifier(property.name())) {
                // a property Java could not name
                return null;
            }
            properties.put(property.name(), property);
        }
        visiting.remove(type.qualifiedName());
        return List.copyOf(properties.values());
    }

    // A type with its type variables replaced by what they stand for
    private static TypeReference bound(TypeReference type, Map<String, TypeReference> arguments) {
        if (type.typeVariable()) {
            TypeReference argument = arguments.get(type.name());
            return argument == null ? type : type.nullable() ? argument.asNullable() : argument;
        }
        if (type.arguments().isEmpty()) {
            return type;
        }
        List<TypeReference> replaced = new ArrayList<>();
        type.arguments().forEach(argument -> replaced.add(bound(argument, arguments)));
        return new TypeReference(type.name(), replaced, false, type.nullable(), type.keyed());
    }

    private static void bounds(TypeParameter parameter, Deque<String> named) {
        if (parameter.bound() != null) {
            names(parameter.bound(), named);
        }
    }

    private static void names(TypeReference reference, Deque<String> named) {
        named.add(reference.name());
        reference.arguments().forEach(argument -> names(argument, named));
    }
}
