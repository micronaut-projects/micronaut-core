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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ArrayableClassElement;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeParameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * A type parameter of a TypeScript class or method. As a type it is its bound; the bound is resolved when it is asked
 * for, because it may name the parameter itself.
 */
@Internal
final class TypeScriptGenericPlaceholderElement implements GenericPlaceholderElement, ArrayableClassElement {

    private final TypeScriptProcessingEnvironment environment;
    private final TypeParameter parameter;
    private final @Nullable Element declaringElement;
    private final Supplier<Map<String, ClassElement>> variables;
    private final int arrayDimensions;
    // whether this stands for the variable inside its own bound, where it is followed no further
    private final boolean insideOwnBound;
    private final AnnotationMetadata annotationMetadata;
    private @Nullable ClassElement bound;

    TypeScriptGenericPlaceholderElement(TypeScriptProcessingEnvironment environment, TypeParameter parameter, @Nullable Element declaringElement,
                                        Supplier<Map<String, ClassElement>> variables, int arrayDimensions) {
        this(environment, parameter, declaringElement, variables, arrayDimensions, false);
    }

    private TypeScriptGenericPlaceholderElement(TypeScriptProcessingEnvironment environment, TypeParameter parameter, @Nullable Element declaringElement,
                                                Supplier<Map<String, ClassElement>> variables, int arrayDimensions, boolean insideOwnBound) {
        this(environment, parameter, declaringElement, variables, arrayDimensions, insideOwnBound, AnnotationMetadata.EMPTY_METADATA);
    }

    private TypeScriptGenericPlaceholderElement(TypeScriptProcessingEnvironment environment, TypeParameter parameter, @Nullable Element declaringElement,
                                                Supplier<Map<String, ClassElement>> variables, int arrayDimensions, boolean insideOwnBound,
                                                AnnotationMetadata annotationMetadata) {
        this.annotationMetadata = annotationMetadata;
        this.environment = environment;
        this.parameter = parameter;
        this.declaringElement = declaringElement;
        this.variables = variables;
        this.arrayDimensions = arrayDimensions;
        this.insideOwnBound = insideOwnBound;
    }

    // A number is an int, a long or a double to Java, so what is bounded by number may be any of them
    private @Nullable TypeReference declaredBound() {
        TypeReference declared = parameter.bound();
        return declared != null && declared.name().equals("double") ? TypeReference.of(Number.class.getName()) : declared;
    }

    private ClassElement bound() {
        ClassElement resolved = bound;
        if (resolved == null) {
            TypeReference declared = declaredBound();
            resolved = declared == null ? environment.resolve(TypeReference.OBJECT, Map.of(), true)
                : insideOwnBound ? erasure(declared) : environment.resolve(declared, insideBound(), true);
            bound = resolved;
        }
        return resolved;
    }

    // What the variables stand for inside the bound. The variable is followed no further there, also where it is
    // reached through the bound of another, or whoever follows bounds would never come to an end.
    private Map<String, ClassElement> insideBound() {
        Map<String, ClassElement> scope = new LinkedHashMap<>();
        variables.get().forEach((name, type) -> scope.put(name, type instanceof TypeScriptGenericPlaceholderElement other && !other.insideOwnBound
            ? new TypeScriptGenericPlaceholderElement(environment, other.parameter, other.declaringElement, () -> scope, other.arrayDimensions, false, other.annotationMetadata) : type));
        scope.put(parameter.name(), new TypeScriptGenericPlaceholderElement(environment, parameter, declaringElement, variables, 0, true));
        return scope;
    }

    private ClassElement erasure(TypeReference declared) {
        TypeReference erased = declared;
        for (int depth = 0; erased.typeVariable() && depth < 64; depth++) {
            erased = variables.get().get(erased.name()) instanceof TypeScriptGenericPlaceholderElement other && other.declaredBound() != null ? other.declaredBound() : TypeReference.OBJECT;
        }
        return environment.resolve(TypeReference.of(erased.typeVariable() ? Object.class.getName() : erased.name()), Map.of(), true);
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return annotationMetadata;
    }

    // A visitor asks for the type of a property with the annotations of the property, whatever the type is
    @Override
    public ClassElement withAnnotationMetadata(AnnotationMetadata metadata) {
        return new TypeScriptGenericPlaceholderElement(environment, parameter, declaringElement, variables, arrayDimensions, insideOwnBound, metadata);
    }

    @Override
    public List<? extends ClassElement> getBounds() {
        return List.of(bound());
    }

    @Override
    public boolean isTypeVariable() {
        return true;
    }

    @Override
    public String getVariableName() {
        return parameter.name();
    }

    @Override
    public Optional<Element> getDeclaringElement() {
        return Optional.ofNullable(declaringElement);
    }

    @Override
    public String getName() {
        return bound().getName();
    }

    @Override
    public String getPackageName() {
        return bound().getPackageName();
    }

    @Override
    public boolean isInterface() {
        return bound().isInterface();
    }

    @Override
    public boolean isAssignable(String type) {
        return bound().isAssignable(type);
    }

    // The type arguments of the bound. A variable may be bounded by a type that names the variable again, as in
    // T extends Comparable<T>: there it has no type arguments of its own, or a visitor that follows type arguments
    // would never come to an end.
    @Override
    public Map<String, ClassElement> getTypeArguments() {
        TypeReference declared = declaredBound();
        if (insideOwnBound || declared == null) {
            return Map.of();
        }
        return bound().getTypeArguments();
    }

    @Override
    public Optional<ClassElement> getSuperType() {
        return bound().getSuperType();
    }

    @Override
    public boolean isArray() {
        return arrayDimensions > 0;
    }

    @Override
    public int getArrayDimensions() {
        return arrayDimensions;
    }

    @Override
    public ClassElement withArrayDimensions(int dimensions) {
        return new TypeScriptGenericPlaceholderElement(environment, parameter, declaringElement, variables, dimensions);
    }

    @Override
    public boolean isProtected() {
        return false;
    }

    @Override
    public boolean isPublic() {
        return true;
    }

    @Override
    public Object getNativeType() {
        return parameter;
    }

    @Override
    public String toString() {
        return parameter.name();
    }
}
