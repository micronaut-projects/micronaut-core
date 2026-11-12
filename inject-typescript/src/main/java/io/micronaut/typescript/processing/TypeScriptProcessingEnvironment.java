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

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Module;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the elements of one compilation share: the model of the TypeScript sources, the Java compilation that hosts
 * them, and how a type a source names becomes an element.
 */
@Internal
final class TypeScriptProcessingEnvironment {

    static final String JS_ERROR = "io.micronaut.context.typescript.JsError";
    private static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    private static final Map<String, String> BOXED = Map.of(
        "int", "java.lang.Integer", "long", "java.lang.Long", "double", "java.lang.Double",
        "boolean", "java.lang.Boolean", "void", "java.lang.Void"
    );

    private final JavaVisitorContext java;
    private final Map<String, Type> types = new LinkedHashMap<>();
    private final Map<String, String> modulePaths = new HashMap<>();
    private final Map<String, TypeScriptClassElement> classes = new HashMap<>();
    private final Map<String, Boolean> data = new HashMap<>();
    private final TypeScriptStubs stubs;
    private final TypeScriptAnnotationMetadataBuilder metadataBuilder;
    private final TypeScriptElementAnnotationMetadataFactory metadataFactory;
    private final TypeScriptVisitorContext visitorContext;

    TypeScriptProcessingEnvironment(JavaVisitorContext java, List<Module> modules) {
        this.java = java;
        for (Module module : modules) {
            String file = module.fileName().substring(module.fileName().lastIndexOf('/') + 1);
            String path = "/" + (module.packageName().isEmpty() ? "" : module.packageName().replace('.', '/') + "/")
                + (file.contains(".") ? file.substring(0, file.lastIndexOf('.')) : file) + ".js";
            for (Type type : module.types()) {
                types.put(type.qualifiedName(), type);
                modulePaths.put(type.qualifiedName(), path);
            }
        }
        this.stubs = new TypeScriptStubs(java.getElements(), types, this::isData);
        this.metadataBuilder = new TypeScriptAnnotationMetadataBuilder(java, stubs);
        this.metadataFactory = new TypeScriptElementAnnotationMetadataFactory(false, metadataBuilder, java.getElementAnnotationMetadataFactory());
        this.visitorContext = new TypeScriptVisitorContext(this);
    }

    JavaVisitorContext java() {
        return java;
    }

    Map<String, Type> types() {
        return types;
    }

    /**
     * @param qualifiedName The name of a type of the sources
     * @return The absolute path the JavaScript module that declares it is imported by at run time
     */
    String modulePath(String qualifiedName) {
        String path = modulePaths.get(qualifiedName);
        if (path == null) {
            throw new IllegalArgumentException("Not a type of the sources: " + qualifiedName);
        }
        return path;
    }

    /**
     * Whether the objects of a class are data: the class, or one it extends, is marked as introspected, by the
     * annotation itself or by one that carries it. The Java type of such a class keeps the values of the properties,
     * and an object is copied when it passes between Java and JavaScript. It is decided from the decorators as they
     * are written, since it shapes the Java type and is asked before that type exists.
     *
     * @param type A type of the sources
     * @return Whether its objects are data
     */
    boolean isData(Type type) {
        if (!type.isClass()) {
            return false;
        }
        Boolean known = data.get(type.qualifiedName());
        if (known == null) {
            // a class that extends itself is refused by the compiler, so the chain ends
            data.put(type.qualifiedName(), false);
            TypeReference superclass = type.superclass();
            Type extended = superclass == null ? null : types.get(superclass.name());
            known = isIntrospected(type.annotations(), new HashSet<>()) || extended != null && isData(extended) || isException(type);
            data.put(type.qualifiedName(), known);
        }
        return known;
    }

    /**
     * Whether a class is an exception to Java: it extends {@code Error}, itself or through the classes it extends,
     * and its module exports it. Its Java type is written like that of a data class, on top of the Java exception
     * every error of TypeScript is, so an error is copied to Java with its properties and caught there by its type.
     * A class the module keeps to itself has no such type, since the run time could not tell its errors from others.
     *
     * @param type A type of the sources
     * @return Whether its objects are exceptions Java knows by their type
     */
    boolean isException(Type type) {
        Type current = type;
        for (int depth = 0; current != null && current.isClass() && current.exportName() != null && depth < 64; depth++) {
            TypeReference superclass = current.superclass();
            if (superclass == null) {
                return false;
            }
            if (superclass.name().equals(JS_ERROR)) {
                return true;
            }
            current = types.get(superclass.name());
        }
        return false;
    }

    private boolean isIntrospected(List<Annotation> annotations, Set<String> seen) {
        for (Annotation annotation : annotations) {
            String name = annotation.name();
            if (name.equals(INTROSPECTED)) {
                return true;
            }
            if (!seen.add(name)) {
                continue;
            }
            Type declared = types.get(name);
            if (declared != null ? isIntrospected(declared.annotations(), seen) : java.getClassElement(name).filter(type -> type.hasStereotype(INTROSPECTED)).isPresent()) {
                return true;
            }
        }
        return false;
    }

    TypeScriptStubs stubs() {
        return stubs;
    }

    TypeScriptAnnotationMetadataBuilder metadataBuilder() {
        return metadataBuilder;
    }

    TypeScriptElementAnnotationMetadataFactory metadataFactory() {
        return metadataFactory;
    }

    TypeScriptVisitorContext visitorContext() {
        return visitorContext;
    }

    /**
     * @return The classes and interfaces the sources declare
     */
    Collection<TypeScriptClassElement> classElements() {
        List<TypeScriptClassElement> elements = new ArrayList<>();
        for (Type type : types.values()) {
            if (!type.isAnnotation()) {
                elements.add(classElement(type));
            }
        }
        return elements;
    }

    /**
     * @param type A type of the sources
     * @return Its element, with its type parameters unbound
     */
    TypeScriptClassElement classElement(Type type) {
        return classes.computeIfAbsent(type.qualifiedName(), ignored -> new TypeScriptClassElement(this, type, null, 0));
    }

    /**
     * @param name A qualified name
     * @return The element of the TypeScript type of that name, or null if the sources declare none
     */
    @Nullable TypeScriptClassElement findClassElement(String name) {
        Type type = types.get(name);
        return type == null || type.isAnnotation() ? null : classElement(type);
    }

    /**
     * Turns a type a source names into an element.
     *
     * @param reference The type
     * @param variables What the type variables in scope stand for
     * @param boxed Whether a primitive has to be an object, as it has as a type argument
     * @return The element: of a TypeScript type, of a Java type, or what a type variable stands for
     */
    ClassElement resolve(TypeReference reference, Map<String, ClassElement> variables, boolean boxed) {
        String name = reference.name();
        if (reference.typeVariable()) {
            ClassElement bound = variables.get(name);
            return bound != null ? bound : javaType(Object.class.getName());
        }
        String wrapper = BOXED.get(name);
        if (wrapper != null) {
            boolean isVoid = name.equals("void");
            if (!boxed && (isVoid || !reference.nullable())) {
                return isVoid ? PrimitiveElement.VOID : PrimitiveElement.valueOf(name);
            }
            name = wrapper;
        }
        List<ClassElement> arguments = new ArrayList<>(reference.arguments().size());
        for (TypeReference argument : reference.arguments()) {
            arguments.add(resolve(argument, variables, true));
        }
        TypeScriptClassElement declared = findClassElement(name);
        ClassElement element = declared != null ? declared : javaType(name);
        if (arguments.isEmpty()) {
            // a generic type named without type arguments is a raw type, as it is in Java
            return element.getDeclaredGenericPlaceholders().isEmpty() ? element : element.withTypeArguments(Map.of());
        }
        return element.withTypeArguments(arguments);
    }

    private ClassElement javaType(String name) {
        return java.getClassElement(name)
            .orElseThrow(() -> new IllegalStateException("The type " + name + " is neither a type of the application nor on its class path"));
    }
}
