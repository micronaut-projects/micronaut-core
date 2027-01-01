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
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeKind;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves TypeScript {@link TypeReference}s and supertypes into Micronaut {@link ClassElement}s with nullability
 * type-use metadata.
 */
@Internal
final class TypeScriptTypeResolver {

    static final Map<String, String> BOXED = Map.of(
        "int", "java.lang.Integer", "long", "java.lang.Long", "double", "java.lang.Double",
        "boolean", "java.lang.Boolean", "void", "java.lang.Void"
    );
    private static final String BYTES = "byte[]";

    private final TypeScriptProcessingEnvironment environment;
    private final JavaVisitorContext java;
    private final Map<String, Type> types;

    TypeScriptTypeResolver(TypeScriptProcessingEnvironment environment, JavaVisitorContext java, Map<String, Type> types) {
        this.environment = environment;
        this.java = java;
        this.types = types;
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
        if (name.equals(BYTES)) {
            // the bytes of the helper module: Java's own array, which is no list of numbers
            return PrimitiveElement.BYTE.toArray();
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
            arguments.add(use(argument, resolve(argument, variables, true)));
        }
        TypeScriptClassElement declared = environment.findClassElement(name);
        if (declared != null && !environment.hasJavaType(declared.getNativeType())) {
            // nothing of Java stands for it
            return javaType(declared.getNativeType().kind() == TypeKind.UNION ? String.class.getName() : Object.class.getName());
        }
        ClassElement element = declared != null ? declared : declaredAnnotation(name) ? annotationType(name) : javaType(name);
        if (arguments.isEmpty()) {
            // a generic type named without type arguments is a raw type, as it is in Java
            return element.getDeclaredGenericPlaceholders().isEmpty() ? element : element.withTypeArguments(Map.of());
        }
        List<? extends GenericPlaceholderElement> placeholders = element.getDeclaredGenericPlaceholders();
        if (arguments.size() != placeholders.size() || arguments.stream().anyMatch(PrimitiveElement.class::isInstance)) {
            // Bytes as a type argument, a publisher of them: an array of a primitive has no type of the Java
            // compiler behind it, which binding by position asks every argument for. And a type parameter of
            // TypeScript that has a default may be given no argument, Box<number> for Box<T, U = string>: Java
            // has no default, and the parameter stands for what it is bound by.
            Map<String, ClassElement> bound = new LinkedHashMap<>();
            for (int i = 0; i < placeholders.size(); i++) {
                GenericPlaceholderElement placeholder = placeholders.get(i);
                List<? extends ClassElement> bounds = placeholder.getBounds();
                bound.put(placeholder.getVariableName(), i < arguments.size() ? arguments.get(i)
                    : bounds.isEmpty() ? javaType(Object.class.getName()) : bounds.get(0));
            }
            return element.withTypeArguments(bound);
        }
        return element.withTypeArguments(arguments);
    }

    /**
     * Turns the type a member is declared with into an element, which says whether the type may be null.
     *
     * @param reference The type
     * @param variables What the type variables in scope stand for
     * @param boxed Whether a primitive has to be an object, as where the member stands for one of a type variable
     * @return The element
     */
    ClassElement resolveDeclared(TypeReference reference, Map<String, ClassElement> variables, boolean boxed) {
        return use(reference, resolve(reference, variables, boxed));
    }

    /**
     * Resolves what a class extends or implements. A generic type of Java that is named there without type
     * arguments is no raw type, as it is anywhere else: TypeScript reads the defaults of its declaration, which are
     * {@code any}, and the class writes the methods it inherits with those. A raw supertype would erase them, and
     * a method written with the types of the declaration would override nothing. Each type variable is bound to its
     * first bound, which is {@code Object} for most.
     *
     * @param reference What the class names
     * @param variables The type variables of the class
     * @return The supertype
     */
    ClassElement supertype(TypeReference reference, Map<String, ClassElement> variables) {
        ClassElement resolved = resolve(reference, variables, true);
        if (!reference.arguments().isEmpty() || resolved instanceof TypeScriptClassElement) {
            return resolved;
        }
        List<? extends GenericPlaceholderElement> placeholders = resolved.getDeclaredGenericPlaceholders();
        if (placeholders.isEmpty()) {
            return resolved;
        }
        Map<String, ClassElement> bound = new LinkedHashMap<>();
        for (GenericPlaceholderElement placeholder : placeholders) {
            List<? extends ClassElement> bounds = placeholder.getBounds();
            bound.put(placeholder.getVariableName(), bounds.isEmpty() ? javaType(Object.class.getName()) : bounds.get(0));
        }
        return resolved.withTypeArguments(bound);
    }

    // A Java type that may be null, such as the response of Promise<HttpResponse | null>, says so where it is used,
    // which is where Micronaut reads it: Java writes the annotation on the type. A TypeScript class or enum carries
    // the mark itself, since the build asks what it is by its class, and so does a type variable.
    private ClassElement use(TypeReference reference, ClassElement type) {
        if (!reference.nullable() || type.isPrimitive() || type.isArray()) {
            return type;
        }
        if (type instanceof TypeScriptGenericPlaceholderElement variable) {
            return variable.withTypeUse(nullable());
        }
        if (type instanceof TypeScriptClassElement typeScript) {
            return reference.typeVariable() ? type : typeScript.withTypeUse(java.getElementAnnotationMetadataFactory().buildMutable(nullable()));
        }
        // the build asks whether a type of Java is a type variable by its class too: the use of an enum is an enum
        return reference.typeVariable() || type instanceof GenericPlaceholderElement ? type
            : TypeUseClassElement.of(type, java.getElementAnnotationMetadataFactory().buildMutable(nullable()));
    }

    private static MutableAnnotationMetadata nullable() {
        MutableAnnotationMetadata nullable = new MutableAnnotationMetadata();
        nullable.addDeclaredAnnotation(AnnotationUtil.NULLABLE, Map.of());
        return nullable;
    }

    private boolean declaredAnnotation(String name) {
        Type type = types.get(name);
        return type != null && type.isAnnotation();
    }

    // An annotation the sources declare is a Java type once its source is compiled. Until then, where the sources
    // of the classes are written, it is named, which is all that the type argument of a supertype asks of it.
    private ClassElement annotationType(String name) {
        return java.getClassElement(name).orElseGet(() -> ClassElement.of(name));
    }

    private ClassElement javaType(String name) {
        return java.getClassElement(name)
            .orElseThrow(() -> new IllegalStateException("The type " + name + " is neither a type of the application nor on its class path"));
    }
}
