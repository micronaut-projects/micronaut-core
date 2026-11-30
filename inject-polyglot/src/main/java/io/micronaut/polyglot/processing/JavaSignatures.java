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
package io.micronaut.polyglot.processing;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import io.micronaut.expressions.parser.ast.util.TypeDescriptors;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Renders the types of Java signatures from Micronaut elements as Sourcegen types: erasure, type arguments,
 * wildcards, raw types, the type variables of methods and the bounds inferred for them, and the substitution of the
 * type arguments a guest language class binds of the Java types it extends and implements.
 *
 * <p>The element of a class declared in a guest language implements {@link GuestClassElement}, which is all this
 * class knows of the language.</p>
 */
@Internal
@Experimental
public final class JavaSignatures {

    private JavaSignatures() {
    }

    /**
     * A reference to a type with the type arguments it is given, as a signature names it: {@code List<String>} for a
     * list of strings. A reference that has to stay raw is rendered raw. The type carries no type annotations:
     * the language adds those it copies.
     *
     * @param anInterface The type, an interface or a class
     * @return The type with its type arguments
     */
    public static TypeDef parameterizedType(ClassElement anInterface) {
        Map<String, ClassElement> typeArguments = resolvedTypeArguments(anInterface);
        TypeDef interfaceTypeDef = javaClassType(anInterface);
        List<? extends GenericPlaceholderElement> declaredPlaceholders = anInterface.getDeclaredGenericPlaceholders();
        if (!typeArguments.isEmpty() && !rendersRaw(anInterface, typeArguments, declaredPlaceholders)) {
            List<TypeDef> resolvedTypeArguments = new ArrayList<>(typeArguments.size());
            int index = 0;
            for (Map.Entry<String, ClassElement> entry : typeArguments.entrySet()) {
                GenericPlaceholderElement placeholder = placeholderFor(declaredPlaceholders, entry.getKey(), index++);
                resolvedTypeArguments.add(sourceTypeArgument(entry.getValue(), placeholder));
            }
            interfaceTypeDef = TypeDef.parameterized(javaClassType(anInterface), resolvedTypeArguments);
        }
        return interfaceTypeDef;
    }

    /**
     * The type arguments of a reference to a type by the name of the type variable they bind, in declaration order.
     * A reference that only knows the types it binds in order is matched to the declared type variables.
     *
     * @param classElement The type
     * @return The type arguments, empty if the type has none
     */
    public static Map<String, ClassElement> resolvedTypeArguments(ClassElement classElement) {
        Map<String, ClassElement> typeArguments = classElement.getTypeArguments();
        if (!typeArguments.isEmpty()) {
            return typeArguments;
        }
        List<? extends ClassElement> boundTypes = classElement.getBoundGenericTypes();
        if (boundTypes.isEmpty()) {
            return Map.of();
        }
        List<? extends GenericPlaceholderElement> placeholders = classElement.getDeclaredGenericPlaceholders();
        if (placeholders.isEmpty()) {
            placeholders = classElement.getRawClassElement().getDeclaredGenericPlaceholders();
        }
        if (placeholders.size() != boundTypes.size()) {
            return Map.of();
        }
        Map<String, ClassElement> resolved = new LinkedHashMap<>(boundTypes.size());
        for (int i = 0; i < placeholders.size(); i++) {
            resolved.put(placeholders.get(i).getVariableName(), boundTypes.get(i));
        }
        return resolved;
    }

    /**
     * The type arguments a method of a generic type is declared with when it is reached through a reference to the
     * type or to a subtype of it: the arguments of the type that declares the method, found through the interfaces
     * the reference inherits, with the type variables of each substituted by the arguments given to it.
     *
     * @param anInterface The reference to the type, an interface or a class, the method is reached through
     * @param method      The method
     * @return The type arguments by the name of the type variable they bind, empty if there are none
     */
    public static Map<String, ClassElement> resolvedInterfaceMethodTypeArguments(ClassElement anInterface, MethodElement method) {
        ClassElement declaringType = method.getDeclaringType();
        Map<String, ClassElement> inheritedTypeArguments = resolveInheritedInterfaceTypeArguments(anInterface, declaringType.getName(), new HashSet<>());
        if (!inheritedTypeArguments.isEmpty()) {
            return inheritedTypeArguments;
        }
        Map<String, ClassElement> directTypeArguments = resolvedTypeArguments(anInterface);
        Map<String, ClassElement> declaringTypeArguments = anInterface.getTypeArguments(declaringType.getName());
        if (declaringTypeArguments.isEmpty()) {
            declaringTypeArguments = anInterface.getAllTypeArguments().getOrDefault(declaringType.getName(), Map.of());
        }
        if (declaringTypeArguments.isEmpty()) {
            declaringTypeArguments = anInterface.getTypeArguments(declaringType.getRawClassElement().getName());
        }
        if (declaringTypeArguments.isEmpty()) {
            declaringTypeArguments = anInterface.getAllTypeArguments().getOrDefault(declaringType.getRawClassElement().getName(), Map.of());
        }
        if (directTypeArguments.isEmpty()) {
            return declaringTypeArguments;
        }
        if (declaringTypeArguments.isEmpty()) {
            return directTypeArguments;
        }
        Map<String, ClassElement> resolved = new LinkedHashMap<>(directTypeArguments);
        resolved.putAll(declaringTypeArguments);
        return resolved;
    }

    private static Map<String, ClassElement> resolveInheritedInterfaceTypeArguments(
        ClassElement type,
        String targetTypeName,
        Set<String> visitedTypes
    ) {
        String visitedKey = type.getName() + resolvedTypeArguments(type);
        if (!visitedTypes.add(visitedKey)) {
            return Map.of();
        }
        Map<String, ClassElement> typeArguments = resolvedTypeArguments(type);
        if (sameRawTypeName(type, targetTypeName)) {
            return typeArguments;
        }
        for (ClassElement anInterface : type.getInterfaces()) {
            ClassElement resolvedInterface = withSubstitutedTypeArguments(anInterface, typeArguments);
            Map<String, ClassElement> resolvedTypeArguments = resolveInheritedInterfaceTypeArguments(resolvedInterface, targetTypeName, visitedTypes);
            if (!resolvedTypeArguments.isEmpty()) {
                return resolvedTypeArguments;
            }
        }
        // and the superclass, which declares the method or inherits it from an interface of its own
        ClassElement superType = type.isInterface() ? null : type.getSuperType().orElse(null);
        if (superType != null && !isObjectType(superType)) {
            return resolveInheritedInterfaceTypeArguments(withSubstitutedTypeArguments(superType, typeArguments), targetTypeName, visitedTypes);
        }
        return Map.of();
    }

    private static ClassElement withSubstitutedTypeArguments(
        ClassElement type,
        Map<String, ClassElement> replacements
    ) {
        Map<String, ClassElement> typeArguments = substituteTypeArguments(resolvedTypeArguments(type), replacements);
        if (typeArguments.isEmpty()) {
            return type;
        }
        try {
            return type.withTypeArguments(typeArguments);
        } catch (UnsupportedOperationException e) {
            return type;
        }
    }

    private static Map<String, ClassElement> substituteTypeArguments(
        Map<String, ClassElement> typeArguments,
        Map<String, ClassElement> replacements
    ) {
        if (typeArguments.isEmpty() || replacements.isEmpty()) {
            return typeArguments;
        }
        Map<String, ClassElement> substituted = new LinkedHashMap<>(typeArguments.size());
        for (Map.Entry<String, ClassElement> entry : typeArguments.entrySet()) {
            substituted.put(entry.getKey(), substituteTypeArgument(entry.getValue(), replacements));
        }
        return substituted;
    }

    private static ClassElement substituteTypeArgument(
        ClassElement type,
        Map<String, ClassElement> replacements
    ) {
        if (type instanceof GenericPlaceholderElement placeholder) {
            ClassElement replacement = replacements.get(placeholder.getVariableName());
            if (replacement != null) {
                return replacement;
            }
        }
        if (type instanceof WildcardElement) {
            return type;
        }
        Map<String, ClassElement> typeArguments = type.getTypeArguments();
        if (typeArguments.isEmpty()) {
            return type;
        }
        Map<String, ClassElement> substituted = substituteTypeArguments(typeArguments, replacements);
        if (substituted.equals(typeArguments)) {
            return type;
        }
        try {
            return type.withTypeArguments(substituted);
        } catch (UnsupportedOperationException e) {
            return type;
        }
    }

    /**
     * Whether a type, or the raw type of it, has the given name.
     *
     * @param type           The type
     * @param targetTypeName The name
     * @return Whether the type is named so
     */
    public static boolean sameRawTypeName(ClassElement type, String targetTypeName) {
        if (type.getName().equals(targetTypeName)) {
            return true;
        }
        try {
            return type.getRawClassElement().getName().equals(targetTypeName);
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    /**
     * A type as the source of a signature names it, see {@link #sourceSignatureType(ClassElement, boolean, Map)}.
     *
     * @param anInterface The type
     * @return The type of the signature
     */
    public static TypeDef sourceSignatureType(ClassElement anInterface) {
        return sourceSignatureType(anInterface, false, Map.of());
    }

    /**
     * A type as the source of a signature names it: a type variable of a method stays a variable, a type variable
     * of a type is replaced by the argument given for it or by what the element resolved it to, a wildcard keeps its
     * bound, a raw reference stays raw and any other reference is given its type arguments.
     *
     * @param anInterface            The type
     * @param typeArgument           Whether the type is rendered as a type argument, where a primitive is boxed
     * @param signatureTypeArguments The type arguments that replace type variables, by the name of the variable
     * @return The type of the signature
     */
    public static TypeDef sourceSignatureType(
        ClassElement anInterface,
        boolean typeArgument,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        if (anInterface.isArray() && (anInterface instanceof GenericPlaceholderElement || anInterface instanceof WildcardElement)) {
            // E[] / E... keeps its array shape around the resolved type variable
            return sourceSignatureType(anInterface.fromArray(), typeArgument, signatureTypeArguments).array(anInterface.getArrayDimensions());
        }
        if (anInterface instanceof WildcardElement wildcardElement) {
            if (!wildcardElement.getLowerBounds().isEmpty()) {
                return TypeDef.wildcardSupertypeOf(sourceSignatureType(wildcardElement.getLowerBounds().getFirst(), true, signatureTypeArguments));
            }
            if (!wildcardElement.getUpperBounds().isEmpty()) {
                ClassElement upperBound = wildcardElement.getUpperBounds().getFirst();
                if (!Object.class.getName().equals(upperBound.getName())) {
                    return TypeDef.wildcardSubtypeOf(sourceSignatureType(upperBound, true, signatureTypeArguments));
                }
            }
            return TypeDef.wildcard();
        }
        if (anInterface instanceof GenericPlaceholderElement placeholder) {
            // a type variable of a method hides the one of the type that has its name: no argument of the type is
            // given for it
            if (isMethodTypeVariable(placeholder)) {
                return TypeDef.variable(placeholder.getVariableName());
            }
            ClassElement resolvedTypeArgument = resolveMappedTypeArgument(signatureTypeArguments.get(placeholder.getVariableName()));
            if (resolvedTypeArgument != null && !samePlaceholderType(placeholder, resolvedTypeArgument)) {
                // the argument is rendered without the variable it replaced: it may name a variable of another
                // type by the same name, which would be replaced by itself for ever
                return sourceSignatureType(resolvedTypeArgument, typeArgument, without(signatureTypeArguments, placeholder.getVariableName()));
            }
            Optional<ClassElement> resolved = placeholder.getResolved();
            if (resolved.isPresent() && !samePlaceholderType(placeholder, resolved.get())) {
                return sourceSignatureType(resolved.get(), typeArgument, signatureTypeArguments);
            }
            if (placeholder.isRawType()) {
                return boundSignatureType(placeholder, typeArgument, signatureTypeArguments);
            }
            return TypeDef.variable(placeholder.getVariableName());
        }
        if (anInterface.isArray()) {
            return TypeDef.of(anInterface);
        }
        if (anInterface.isPrimitive()) {
            TypeDef primitiveType = TypeDef.of(anInterface);
            if (typeArgument && TypeDef.Primitive.VOID.equals(primitiveType)) {
                return ClassTypeDef.of(Void.class);
            }
            return typeArgument ? TypeDescriptors.toBoxedIfNecessary(primitiveType) : primitiveType;
        }
        if (anInterface.isRawType()) {
            return javaClassType(anInterface);
        }
        Map<String, ClassElement> typeArguments = resolvedTypeArguments(anInterface);
        TypeDef interfaceTypeDef = javaClassType(anInterface);
        List<? extends GenericPlaceholderElement> declaredPlaceholders = anInterface.getDeclaredGenericPlaceholders();
        if (!typeArguments.isEmpty() && !rendersRaw(anInterface, typeArguments, declaredPlaceholders)) {
            List<TypeDef> resolvedTypeArguments = new ArrayList<>(typeArguments.size());
            int index = 0;
            for (Map.Entry<String, ClassElement> entry : typeArguments.entrySet()) {
                GenericPlaceholderElement placeholder = placeholderFor(declaredPlaceholders, entry.getKey(), index++);
                resolvedTypeArguments.add(sourceTypeArgument(entry.getValue(), placeholder, signatureTypeArguments));
            }
            interfaceTypeDef = TypeDef.parameterized(javaClassType(anInterface), resolvedTypeArguments);
        }
        return interfaceTypeDef;
    }

    /**
     * A type of the signature of a method that implements or overrides a Java method: the type the Java method
     * declares, with its type variables replaced by the type arguments of the implemented type and, where those give
     * no answer, by the type the implementing method resolved in the same position.
     *
     * @param signatureType          The type the Java method declares
     * @param resolvedType           The type resolved in the same position, if any
     * @param signatureTypeArguments The type arguments that replace type variables, by the name of the variable
     * @return The type of the signature
     */
    public static TypeDef bridgeSignatureType(
        ClassElement signatureType,
        @Nullable ClassElement resolvedType,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        if (signatureType.isArray() && (signatureType instanceof GenericPlaceholderElement || signatureType instanceof WildcardElement)) {
            // E[] / E... keeps its array shape around the resolved type variable
            ClassElement resolvedComponentType = resolvedType != null && resolvedType.isArray() ? resolvedType.fromArray() : resolvedType;
            return bridgeSignatureType(signatureType.fromArray(), resolvedComponentType, signatureTypeArguments).array(signatureType.getArrayDimensions());
        }
        if (signatureType instanceof WildcardElement wildcardElement) {
            // The resolved counterpart of a wildcard is usually a wildcard too: its bound, not the
            // wildcard itself, resolves the signature bound (otherwise `? super T` resolved against
            // `? super Book` would render as `? super ? super Book`).
            WildcardElement resolvedWildcard = resolvedType instanceof WildcardElement wildcard ? wildcard : null;
            if (!wildcardElement.getLowerBounds().isEmpty()) {
                ClassElement resolvedBound = resolvedWildcard == null ? resolvedType : firstOrNull(resolvedWildcard.getLowerBounds());
                return TypeDef.wildcardSupertypeOf(bridgeSignatureType(wildcardElement.getLowerBounds().getFirst(), resolvedBound, signatureTypeArguments));
            }
            if (!wildcardElement.getUpperBounds().isEmpty()) {
                ClassElement upperBound = wildcardElement.getUpperBounds().getFirst();
                if (!Object.class.getName().equals(upperBound.getName())) {
                    ClassElement resolvedBound = resolvedWildcard == null ? resolvedType : firstOrNull(resolvedWildcard.getUpperBounds());
                    return TypeDef.wildcardSubtypeOf(bridgeSignatureType(upperBound, resolvedBound, signatureTypeArguments));
                }
            }
            if (resolvedWildcard != null) {
                return sourceSignatureType(resolvedWildcard, true, signatureTypeArguments);
            }
            if (resolvedType != null && !isObjectType(resolvedType)) {
                return TypeDef.wildcardSubtypeOf(sourceSignatureType(resolvedType, true, signatureTypeArguments));
            }
            return TypeDef.wildcard();
        }
        if (signatureType instanceof GenericPlaceholderElement placeholder) {
            // as in sourceSignatureType: a type variable of a method is never an argument of the type, and an
            // argument is rendered without the variable it replaced
            if (isMethodTypeVariable(placeholder)) {
                return TypeDef.variable(placeholder.getVariableName());
            }
            ClassElement resolvedTypeArgument = resolveMappedTypeArgument(signatureTypeArguments.get(placeholder.getVariableName()));
            if (resolvedTypeArgument != null && !samePlaceholderType(placeholder, resolvedTypeArgument)) {
                return sourceSignatureType(resolvedTypeArgument, false, without(signatureTypeArguments, placeholder.getVariableName()));
            }
            if (resolvedType != null && !isObjectType(resolvedType)) {
                return sourceSignatureType(resolvedType, false, signatureTypeArguments);
            }
            Optional<ClassElement> resolved = placeholder.getResolved();
            if (resolved.isPresent() && !samePlaceholderType(placeholder, resolved.get())) {
                return sourceSignatureType(resolved.get(), false, signatureTypeArguments);
            }
            if (placeholder.isRawType()) {
                return boundBridgeSignatureType(placeholder, null, signatureTypeArguments);
            }
            return TypeDef.variable(placeholder.getVariableName());
        }
        if (signatureType.isRawType()) {
            return javaClassType(signatureType);
        }
        Map<String, ClassElement> typeArguments = signatureType.getTypeArguments();
        if (!typeArguments.isEmpty()) {
            if (Class.class.getName().equals(signatureType.getName())) {
                // the class of what the type variable the signature names stands for, by the name of that variable
                ClassElement classArgument = typeArguments.values().iterator().next();
                ClassElement resolvedClassType = firstNonObjectTypeArgument(resolvedType)
                    .orElseGet(() -> classArgument instanceof GenericPlaceholderElement variable && !isMethodTypeVariable(variable)
                        ? signatureTypeArguments.get(variable.getVariableName()) : null);
                if (resolvedClassType != null && !isObjectType(resolvedClassType)) {
                    return TypeDef.parameterized(
                        ClassTypeDef.of(Class.class),
                        List.of(sourceSignatureType(resolvedClassType, true, signatureTypeArguments))
                    );
                }
            }
            List<? extends GenericPlaceholderElement> declaredPlaceholders = signatureType.getDeclaredGenericPlaceholders();
            if (rendersRaw(signatureType, typeArguments, declaredPlaceholders)) {
                return javaClassType(signatureType);
            }
            Map<String, ClassElement> resolvedTypeArguments = resolvedType == null ? Map.of() : resolvedType.getTypeArguments();
            List<TypeDef> resolvedTypeDefs = new ArrayList<>(typeArguments.size());
            int index = 0;
            for (Map.Entry<String, ClassElement> entry : typeArguments.entrySet()) {
                GenericPlaceholderElement placeholder = placeholderFor(declaredPlaceholders, entry.getKey(), index++);
                ClassElement resolvedTypeArgument = resolvedTypeArguments.get(entry.getKey());
                if (resolvedTypeArgument == null && index <= resolvedTypeArguments.size()) {
                    resolvedTypeArgument = resolvedTypeArguments.values().stream().skip(index - 1L).findFirst().orElse(null);
                }
                if (resolvedTypeArgument == null && isObjectType(entry.getValue())) {
                    resolvedTypeArgument = signatureTypeArguments.get(entry.getKey());
                }
                if (resolvedTypeArgument == null
                    && isObjectType(entry.getValue())
                    && typeArguments.size() == 1
                    && signatureTypeArguments.size() == 1) {
                    resolvedTypeArgument = signatureTypeArguments.values().iterator().next();
                }
                resolvedTypeDefs.add(bridgeTypeArgument(entry.getValue(), resolvedTypeArgument, placeholder, signatureTypeArguments));
            }
            return TypeDef.parameterized(javaClassType(signatureType), resolvedTypeDefs);
        }
        if (isObjectType(signatureType) && resolvedType != null && !isObjectType(resolvedType)) {
            return sourceSignatureType(resolvedType, false, signatureTypeArguments);
        }
        if (resolvedType != null
            && !signatureType.getName().equals(resolvedType.getName())
            && isResolvedInterfaceTypeArgument(resolvedType, signatureTypeArguments)) {
            return sourceSignatureType(resolvedType, false, signatureTypeArguments);
        }
        return sourceSignatureType(signatureType, false, signatureTypeArguments);
    }

    // The type arguments without the one of a variable
    private static Map<String, ClassElement> without(Map<String, ClassElement> typeArguments, String variableName) {
        if (!typeArguments.containsKey(variableName)) {
            return typeArguments;
        }
        Map<String, ClassElement> remaining = new LinkedHashMap<>(typeArguments);
        remaining.remove(variableName);
        return remaining;
    }

    private static Optional<ClassElement> firstNonObjectTypeArgument(@Nullable ClassElement type) {
        if (type == null) {
            return Optional.empty();
        }
        return type.getTypeArguments().values()
            .stream()
            .filter(typeArgument -> !isObjectType(typeArgument))
            .findFirst();
    }

    private static @Nullable ClassElement resolveMappedTypeArgument(@Nullable ClassElement typeArgument) {
        if (typeArgument instanceof GenericPlaceholderElement placeholder) {
            Optional<ClassElement> resolved = placeholder.getResolved();
            if (resolved.isPresent() && !placeholder.equals(resolved.get())) {
                return resolved.get();
            }
            if (placeholder.isRawType()) {
                return firstBound(placeholder);
            }
        }
        return typeArgument;
    }

    private static boolean isResolvedInterfaceTypeArgument(
        ClassElement resolvedType,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        return signatureTypeArguments.values()
            .stream()
            .anyMatch(typeArgument -> typeArgument.getName().equals(resolvedType.getName()));
    }

    private static TypeDef bridgeTypeArgument(
        ClassElement signatureTypeArgument,
        @Nullable ClassElement resolvedTypeArgument,
        @Nullable GenericPlaceholderElement placeholder,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        if (placeholder != null && isDeclaredPlaceholderArgument(signatureTypeArgument, placeholder)) {
            return boundBridgeSignatureType(placeholder, resolvedTypeArgument, signatureTypeArguments);
        }
        return bridgeSignatureType(signatureTypeArgument, resolvedTypeArgument, signatureTypeArguments);
    }

    private static boolean isDeclaredPlaceholderArgument(
        ClassElement typeArgument,
        @Nullable GenericPlaceholderElement placeholder
    ) {
        if (placeholder == null || !(typeArgument instanceof GenericPlaceholderElement argumentPlaceholder)) {
            return false;
        }
        return samePlaceholder(argumentPlaceholder, placeholder);
    }

    private static TypeDef sourceTypeArgument(ClassElement typeArgument, @Nullable GenericPlaceholderElement placeholder) {
        return sourceTypeArgument(typeArgument, placeholder, Map.of());
    }

    private static TypeDef sourceTypeArgument(
        ClassElement typeArgument,
        @Nullable GenericPlaceholderElement placeholder,
        Map<String, ClassElement> resolvedTypeArguments
    ) {
        if (typeArgument instanceof WildcardElement) {
            return sourceSignatureType(typeArgument, true, resolvedTypeArguments);
        }
        if (typeArgument instanceof GenericPlaceholderElement
            && (placeholder == null || !isDeclaredPlaceholderArgument(typeArgument, placeholder))) {
            return sourceSignatureType(typeArgument, true, resolvedTypeArguments);
        }
        if (placeholder != null) {
            if (isDeclaredPlaceholderArgument(typeArgument, placeholder)) {
                return boundSignatureType(placeholder, true, resolvedTypeArguments);
            }
            if (isObjectType(typeArgument)) {
                Optional<ClassElement> bound = firstNonObjectBound(placeholder);
                if (bound.isPresent() && !referencesPlaceholder(bound.get(), placeholder, new HashSet<>())) {
                    return sourceSignatureType(bound.get(), true, resolvedTypeArguments);
                }
            }
        }
        return sourceSignatureType(typeArgument, true, resolvedTypeArguments);
    }

    private static @Nullable GenericPlaceholderElement placeholderFor(
        List<? extends GenericPlaceholderElement> placeholders,
        String variableName,
        int index
    ) {
        for (GenericPlaceholderElement placeholder : placeholders) {
            if (placeholder.getVariableName().equals(variableName)) {
                return placeholder;
            }
        }
        return index < placeholders.size() ? placeholders.get(index) : null;
    }

    private static Optional<ClassElement> firstNonObjectBound(GenericPlaceholderElement placeholder) {
        for (ClassElement bound : placeholder.getBounds()) {
            if (!isObjectType(bound)) {
                return Optional.of(bound);
            }
        }
        return Optional.empty();
    }

    /**
     * Whether a type is {@code Object} itself: not an array of it and without type arguments.
     *
     * @param classElement The type
     * @return Whether the type is {@code Object}
     */
    public static boolean isObjectType(ClassElement classElement) {
        return Object.class.getName().equals(classElement.getName())
            && classElement.getTypeArguments().isEmpty()
            && !classElement.isArray();
    }

    /**
     * The erasure of a type: a type variable erases to what it resolves to or to its first bound, a wildcard to its
     * upper bound and a parameterized type to its raw type.
     *
     * @param t The type
     * @return The erased type
     */
    public static TypeDef erasedType(ClassElement t) {
        if (t.isArray() && (t instanceof GenericPlaceholderElement || t instanceof WildcardElement)) {
            // T[] erases to the array of the erasure of T
            ClassElement component = t;
            while (component.isArray()) {
                component = component.fromArray();
            }
            return erasedType(component).array(t.getArrayDimensions());
        }
        if (t instanceof GenericPlaceholderElement placeholder) {
            return erasedType(resolvedOrFirstBound(placeholder));
        }
        if (t instanceof WildcardElement wildcard) {
            return erasedType(wildcardErasure(wildcard));
        }
        if (t.isPrimitive() || t.isArray()) {
            return TypeDef.of(t);
        }
        String javaTypeName = javaTypeName(t);
        if (!t.getTypeArguments().isEmpty() || !javaTypeName.equals(t.getName())) {
            return ClassTypeDef.of(javaTypeName);
        }
        return TypeDef.of(t);
    }

    /**
     * Declares the type variables of a method on the method that is generated for it.
     *
     * @param methodElement The method
     * @param methodBuilder The builder of the generated method
     */
    public static void addMethodTypeVariables(MethodElement methodElement, MethodDef.MethodDefBuilder methodBuilder) {
        addMethodTypeVariables(methodElement, methodBuilder, Map.of());
    }

    private static void addMethodTypeVariables(
        MethodElement methodElement,
        MethodDef.MethodDefBuilder methodBuilder,
        Map<String, ClassElement> resolvedTypeArguments
    ) {
        addMethodTypeVariables(methodElement, methodBuilder, resolvedTypeArguments, Map.of());
    }

    private static void addMethodTypeVariables(
        MethodElement methodElement,
        MethodDef.MethodDefBuilder methodBuilder,
        Map<String, ClassElement> resolvedTypeArguments,
        Map<String, ClassElement> inferredMethodBounds
    ) {
        methodTypeVariables(methodElement, resolvedTypeArguments, inferredMethodBounds).forEach(methodBuilder::addTypeVariable);
    }

    /**
     * The type variables a method declares, with their bounds. A variable that declares no bound takes the bound
     * inferred for it, if there is one.
     *
     * @param methodElement         The method
     * @param resolvedTypeArguments The type arguments that replace type variables in the bounds, by the name of the
     *                              variable
     * @param inferredMethodBounds  The bounds inferred for the type variables of the method, by the name of the
     *                              variable, see {@link #inferMethodTypeBounds(MethodElement, MethodElement)}
     * @return The type variables, in declaration order
     */
    public static List<TypeDef.TypeVariable> methodTypeVariables(
        MethodElement methodElement,
        Map<String, ClassElement> resolvedTypeArguments,
        Map<String, ClassElement> inferredMethodBounds
    ) {
        List<TypeDef.TypeVariable> typeVariables = new ArrayList<>();
        for (GenericPlaceholderElement placeholder : methodElement.getDeclaredTypeVariables()) {
            List<TypeDef> bounds = placeholder.getBounds().stream()
                .filter(bound -> !Object.class.getName().equals(bound.getName()))
                .map(bound -> typeVariableReferencesAsClassNames(sourceSignatureType(bound, true, resolvedTypeArguments)))
                .toList();
            ClassElement inferredBound = inferredMethodBounds.get(placeholder.getVariableName());
            if (bounds.isEmpty() && inferredBound != null && !isObjectType(inferredBound)) {
                bounds = List.of(sourceSignatureType(inferredBound, true, resolvedTypeArguments));
            }
            typeVariables.add(TypeDef.variable(placeholder.getVariableName(), bounds));
        }
        return typeVariables;
    }

    /**
     * The source generator renders the bounds of a method type variable without the method in
     * scope, so a bound that references another variable of the same method (a variable
     * {@code L} bounded by a list of the variable {@code A}) would print as that variable's
     * bound. A plain class type named like the variable prints as the variable.
     *
     * @param typeDef The bound
     * @return The bound with each reference to a type variable replaced by a class type of the same name
     */
    public static TypeDef typeVariableReferencesAsClassNames(TypeDef typeDef) {
        return switch (typeDef) {
            case TypeDef.TypeVariable typeVariable -> ClassTypeDef.of(typeVariable.name());
            case ClassTypeDef.Parameterized parameterized -> TypeDef.parameterized(
                parameterized.rawType(),
                parameterized.typeArguments().stream().map(JavaSignatures::typeVariableReferencesAsClassNames).toList()
            );
            case TypeDef.Wildcard wildcard -> new TypeDef.Wildcard(
                wildcard.upperBounds().stream().map(JavaSignatures::typeVariableReferencesAsClassNames).toList(),
                wildcard.lowerBounds().stream().map(JavaSignatures::typeVariableReferencesAsClassNames).toList()
            );
            case TypeDef.Array array -> TypeDef.array(typeVariableReferencesAsClassNames(array.componentType()), array.dimensions());
            default -> typeDef;
        };
    }

    private static @Nullable ClassElement firstOrNull(List<? extends ClassElement> elements) {
        return elements.isEmpty() ? null : elements.getFirst();
    }

    /**
     * The type arguments of a signature without those named like a type variable the method itself declares: within
     * the method the name is the variable of the method, not that of the type.
     *
     * @param signatureTypeArguments The type arguments, by the name of the type variable they bind
     * @param signatureMethod        The method
     * @return The type arguments the method does not shadow
     */
    public static Map<String, ClassElement> withoutDeclaredMethodTypeVariables(
        Map<String, ClassElement> signatureTypeArguments,
        MethodElement signatureMethod
    ) {
        List<? extends GenericPlaceholderElement> methodTypeVariables = signatureMethod.getDeclaredTypeVariables();
        if (signatureTypeArguments.isEmpty() || methodTypeVariables.isEmpty()) {
            return signatureTypeArguments;
        }
        Map<String, ClassElement> resolved = new LinkedHashMap<>(signatureTypeArguments);
        for (GenericPlaceholderElement methodTypeVariable : methodTypeVariables) {
            resolved.remove(methodTypeVariable.getVariableName());
        }
        return resolved;
    }

    /**
     * The bounds the types of an implementing method give the type variables of the generic method it implements:
     * where the generic method names one of its type variables, the type the implementing method declares in the
     * same position.
     *
     * @param signatureMethod The generic method
     * @param resolvedMethod  The implementing method
     * @return The inferred bounds, by the name of the type variable
     */
    public static Map<String, ClassElement> inferMethodTypeBounds(
        MethodElement signatureMethod,
        MethodElement resolvedMethod
    ) {
        if (signatureMethod.getDeclaredTypeVariables().isEmpty()) {
            return Map.of();
        }
        Map<String, ClassElement> bounds = new LinkedHashMap<>();
        inferMethodTypeBounds(signatureMethod.getGenericReturnType(), resolvedMethod.getGenericReturnType(), bounds);
        ParameterElement[] signatureParameters = signatureMethod.getParameters();
        ParameterElement[] resolvedParameters = resolvedMethod.getParameters();
        for (int i = 0; i < signatureParameters.length && i < resolvedParameters.length; i++) {
            inferMethodTypeBounds(signatureParameters[i].getGenericType(), resolvedParameters[i].getGenericType(), bounds);
        }
        return bounds;
    }

    private static void inferMethodTypeBounds(
        ClassElement signatureType,
        ClassElement resolvedType,
        Map<String, ClassElement> bounds
    ) {
        if (signatureType instanceof GenericPlaceholderElement placeholder
            && placeholder.getDeclaringElement().filter(MethodElement.class::isInstance).isPresent()) {
            ClassElement bound = resolvedType instanceof GenericPlaceholderElement resolvedPlaceholder
                ? resolvedOrFirstBound(resolvedPlaceholder)
                : resolvedType;
            if (!isObjectType(bound)) {
                bounds.putIfAbsent(placeholder.getVariableName(), bound);
            }
            return;
        }
        Map<String, ClassElement> signatureTypeArguments = signatureType.getTypeArguments();
        Map<String, ClassElement> resolvedTypeArguments = resolvedType.getTypeArguments();
        if (!signatureTypeArguments.isEmpty() && !resolvedTypeArguments.isEmpty()) {
            int index = 0;
            for (Map.Entry<String, ClassElement> entry : signatureTypeArguments.entrySet()) {
                ClassElement resolvedTypeArgument = resolvedTypeArguments.get(entry.getKey());
                if (resolvedTypeArgument == null && index < resolvedTypeArguments.size()) {
                    resolvedTypeArgument = resolvedTypeArguments.values().stream().skip(index).findFirst().orElse(null);
                }
                if (resolvedTypeArgument != null) {
                    inferMethodTypeBounds(entry.getValue(), resolvedTypeArgument, bounds);
                }
                index++;
            }
        }
    }

    /**
     * The name Java source refers to a type by: the name a guest language class gives for the type generated for it,
     * see {@link GuestClassElement#getJavaTypeName()}, and the canonical form of the name of any other type.
     *
     * @param t The type
     * @return The name of the type in Java source
     */
    public static String javaTypeName(ClassElement t) {
        if (t instanceof GuestClassElement guestClassElement) {
            return guestClassElement.getJavaTypeName();
        }
        return t.getName().replace('$', '.');
    }

    /**
     * The raw class type Java source refers to a type by. A type variable is the type it resolves to, or its first
     * bound.
     *
     * @param t The type
     * @return The class type
     */
    public static ClassTypeDef javaClassType(ClassElement t) {
        if (t instanceof GenericPlaceholderElement placeholder) {
            return javaClassType(resolvedOrFirstBound(placeholder));
        }
        return ClassTypeDef.of(javaTypeName(t));
    }

    /**
     * The type a type variable stands for: what it resolves to, or its first bound if it is raw or unresolved.
     *
     * @param placeholder The type variable
     * @return The resolved type or the first bound
     */
    public static ClassElement resolvedOrFirstBound(GenericPlaceholderElement placeholder) {
        if (placeholder.isRawType()) {
            return firstBound(placeholder);
        }
        return placeholder.getResolved().orElseGet(() -> firstBound(placeholder));
    }

    /**
     * The first bound of a type variable, {@code Object} if it declares none.
     *
     * @param placeholder The type variable
     * @return The first bound
     */
    public static ClassElement firstBound(GenericPlaceholderElement placeholder) {
        List<? extends ClassElement> bounds = placeholder.getBounds();
        if (bounds.isEmpty()) {
            return ClassElement.of(Object.class);
        }
        return bounds.getFirst();
    }

    /**
     * The erasure of a wildcard: its upper bound ({@code ? extends X} erases to {@code X},
     * {@code ?} and {@code ? super X} to {@code Object}).
     */
    private static ClassElement wildcardErasure(WildcardElement wildcard) {
        List<? extends ClassElement> upperBounds = wildcard.getUpperBounds();
        if (upperBounds.isEmpty()) {
            return ClassElement.of(Object.class);
        }
        return upperBounds.getFirst();
    }

    /**
     * Whether two placeholders are the same type variable. Placeholders cannot be compared with
     * {@code equals}: a Java placeholder is represented by its bound, so every unbounded type
     * variable equals every other one.
     */
    private static boolean samePlaceholder(GenericPlaceholderElement left, GenericPlaceholderElement right) {
        if (left == right) {
            return true;
        }
        if (!left.getVariableName().equals(right.getVariableName())) {
            return false;
        }
        Optional<Element> leftDeclaring = left.getDeclaringElement();
        Optional<Element> rightDeclaring = right.getDeclaringElement();
        if (leftDeclaring.isEmpty() || rightDeclaring.isEmpty()) {
            return left.equals(right);
        }
        return leftDeclaring.get().equals(rightDeclaring.get());
    }

    /**
     * Whether a type variable is declared by a method, not by a type.
     *
     * @param placeholder The type variable
     * @return Whether a method declares it
     */
    public static boolean isMethodTypeVariable(GenericPlaceholderElement placeholder) {
        return placeholder.getDeclaringElement().filter(MethodElement.class::isInstance).isPresent();
    }

    /**
     * Whether a placeholder already carries the type it resolves to in the signature it was read
     * from, so it must not be re-resolved by name against the type arguments of another declaration.
     *
     * @param placeholder The type variable
     * @return Whether it is resolved to another type
     */
    public static boolean isResolvedPlaceholder(GenericPlaceholderElement placeholder) {
        return !placeholder.isRawType() && placeholder.getResolved().filter(resolved -> !samePlaceholderType(placeholder, resolved)).isPresent();
    }

    private static boolean samePlaceholderType(GenericPlaceholderElement placeholder, ClassElement resolved) {
        return resolved instanceof GenericPlaceholderElement resolvedPlaceholder && samePlaceholder(placeholder, resolvedPlaceholder);
    }

    /**
     * Whether a type mentions the given placeholder in its type arguments or, through other
     * placeholders, in their bounds: expanding such a bound into a signature would never end
     * ({@code B extends Builder<T, B>}, {@code E extends Enum<E>}).
     */
    private static boolean referencesPlaceholder(ClassElement type, GenericPlaceholderElement placeholder, Set<String> visitedPlaceholders) {
        if (type instanceof GenericPlaceholderElement candidate) {
            if (samePlaceholder(candidate, placeholder)) {
                return true;
            }
            if (!visitedPlaceholders.add(placeholderKey(candidate))) {
                return false;
            }
            for (ClassElement bound : candidate.getBounds()) {
                if (referencesPlaceholder(bound, placeholder, visitedPlaceholders)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof WildcardElement wildcard) {
            for (ClassElement bound : wildcard.getUpperBounds()) {
                if (referencesPlaceholder(bound, placeholder, visitedPlaceholders)) {
                    return true;
                }
            }
            for (ClassElement bound : wildcard.getLowerBounds()) {
                if (referencesPlaceholder(bound, placeholder, visitedPlaceholders)) {
                    return true;
                }
            }
            return false;
        }
        for (ClassElement typeArgument : type.getTypeArguments().values()) {
            if (referencesPlaceholder(typeArgument, placeholder, visitedPlaceholders)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a type mentions the given raw type in its type arguments or, through placeholders,
     * in their bounds.
     */
    private static boolean referencesRawType(ClassElement type, String rawTypeName, Set<String> visitedPlaceholders) {
        if (type instanceof GenericPlaceholderElement placeholder) {
            if (!visitedPlaceholders.add(placeholderKey(placeholder))) {
                return false;
            }
            for (ClassElement bound : placeholder.getBounds()) {
                if (referencesRawType(bound, rawTypeName, visitedPlaceholders)) {
                    return true;
                }
            }
            return false;
        }
        if (type instanceof WildcardElement wildcard) {
            for (ClassElement bound : wildcard.getUpperBounds()) {
                if (referencesRawType(bound, rawTypeName, visitedPlaceholders)) {
                    return true;
                }
            }
            for (ClassElement bound : wildcard.getLowerBounds()) {
                if (referencesRawType(bound, rawTypeName, visitedPlaceholders)) {
                    return true;
                }
            }
            return false;
        }
        if (sameRawTypeName(type, rawTypeName)) {
            return true;
        }
        for (ClassElement typeArgument : type.getTypeArguments().values()) {
            if (referencesRawType(typeArgument, rawTypeName, visitedPlaceholders)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a reference to a generic type has to stay raw: one of its type arguments is a
     * variable of the type itself (an unparameterized reference), or the {@code Object} the element
     * model substitutes for a cyclic argument, and that variable's bound refers back to the type
     * ({@code AgentBuilder<T, B extends AgentBuilder<T, ?>>}). Expanding such a bound never ends,
     * and neither its erasure nor {@code Object} is within the bound; the raw type is.
     */
    private static boolean rendersRaw(
        ClassElement type,
        Map<String, ClassElement> typeArguments,
        List<? extends GenericPlaceholderElement> declaredPlaceholders
    ) {
        String rawTypeName = type.getName();
        int index = 0;
        for (Map.Entry<String, ClassElement> entry : typeArguments.entrySet()) {
            GenericPlaceholderElement placeholder = placeholderFor(declaredPlaceholders, entry.getKey(), index++);
            if (placeholder == null) {
                continue;
            }
            ClassElement typeArgument = entry.getValue();
            if (!isDeclaredPlaceholderArgument(typeArgument, placeholder) && !isObjectType(typeArgument)) {
                continue;
            }
            ClassElement bound = firstBound(placeholder);
            if (referencesRawType(bound, rawTypeName, new HashSet<>()) || referencesPlaceholder(bound, placeholder, new HashSet<>())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Identifies a placeholder by its declaring element and variable name. A method is identified by
     * its owner and parameter types, not only its simple name, so the {@code T} of {@code <T> foo(a)}
     * and the {@code T} of {@code <T> foo(a, b)} are distinct keys.
     */
    private static String placeholderKey(GenericPlaceholderElement placeholder) {
        String declaringElement = placeholder.getDeclaringElement().map(element -> {
            if (element instanceof MethodElement methodElement) {
                return methodElement.getOwningType().getName() + "." + methodKey(methodElement);
            }
            return element.getName();
        }).orElse("");
        return declaringElement + "#" + placeholder.getVariableName();
    }

    /**
     * The first bound of a placeholder as a source type. A bound that refers back to the
     * placeholder is rendered as its erasure.
     */
    private static TypeDef boundSignatureType(
        GenericPlaceholderElement placeholder,
        boolean typeArgument,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        ClassElement bound = firstBound(placeholder);
        if (referencesPlaceholder(bound, placeholder, new HashSet<>())) {
            return javaClassType(bound);
        }
        return sourceSignatureType(bound, typeArgument, signatureTypeArguments);
    }

    /**
     * The first bound of a placeholder as a bridge signature type, see {@link #boundSignatureType}.
     */
    private static TypeDef boundBridgeSignatureType(
        GenericPlaceholderElement placeholder,
        @Nullable ClassElement resolvedType,
        Map<String, ClassElement> signatureTypeArguments
    ) {
        ClassElement bound = firstBound(placeholder);
        if (referencesPlaceholder(bound, placeholder, new HashSet<>())) {
            return javaClassType(bound);
        }
        return bridgeSignatureType(bound, resolvedType, signatureTypeArguments);
    }

    /**
     * Identifies a method among the methods of a type by its name and the erased types of its parameters.
     *
     * @param methodElement The method
     * @return The key of the method
     */
    public static String methodKey(MethodElement methodElement) {
        StringBuilder key = new StringBuilder(methodElement.getName()).append('(');
        for (ParameterElement parameter : methodElement.getParameters()) {
            ClassElement type = parameter.getType();
            key.append(type.getName());
            key.append("[]".repeat(type.getArrayDimensions()));
            key.append(';');
        }
        return key.append(')').toString();
    }
}
