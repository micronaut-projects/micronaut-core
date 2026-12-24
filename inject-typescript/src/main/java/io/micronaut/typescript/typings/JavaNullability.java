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
package io.micronaut.typescript.typings;

import java.lang.classfile.Annotation;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeAnnotation;
import java.util.List;
import java.util.stream.Stream;

/**
 * Whether a Java method may return null, a parameter may be given null, or a field may hold null: an annotation named
 * {@code Nullable} says so, on the type, as JSpecify writes it, or on the declaration, as {@code jakarta.annotation}
 * and the legacy annotations of Micronaut write it. An annotation of the class file that the run time does not see,
 * as those of JetBrains, says so too.
 */
final class JavaNullability {

    private static final String NULLABLE = "Nullable;";

    private JavaNullability() {
    }

    /**
     * @param method A method
     * @param target {@link TypeAnnotation.TargetType#METHOD_RETURN} or {@link TypeAnnotation.TargetType#METHOD_FORMAL_PARAMETER}
     * @param parameter The index of the parameter, -1 for what the method returns
     * @return Whether it may be null
     */
    static boolean isNullable(MethodModel method, TypeAnnotation.TargetType target, int parameter) {
        if (typeAnnotations(method).anyMatch(annotation -> {
            TypeAnnotation.TargetInfo info = annotation.targetInfo();
            return info.targetType() == target && annotation.targetPath().isEmpty()
                && (!(info instanceof TypeAnnotation.FormalParameterTarget formal) || formal.formalParameterIndex() == parameter)
                && isNullable(annotation.annotation());
        })) {
            return true;
        }
        if (target == TypeAnnotation.TargetType.METHOD_RETURN) {
            return declarationAnnotations(method).anyMatch(JavaNullability::isNullable);
        }
        return Stream.concat(
            method.findAttribute(Attributes.runtimeVisibleParameterAnnotations()).stream().map(a -> a.parameterAnnotations()),
            method.findAttribute(Attributes.runtimeInvisibleParameterAnnotations()).stream().map(a -> a.parameterAnnotations())
        ).anyMatch(parameters -> parameter >= 0 && parameter < parameters.size() && parameters.get(parameter).stream().anyMatch(JavaNullability::isNullable));
    }

    /**
     * @param field A field
     * @return Whether it may hold null
     */
    static boolean isNullable(FieldModel field) {
        return typeAnnotations(field).anyMatch(annotation -> annotation.targetInfo().targetType() == TypeAnnotation.TargetType.FIELD
                && annotation.targetPath().isEmpty() && isNullable(annotation.annotation()))
            || declarationAnnotations(field).anyMatch(JavaNullability::isNullable);
    }

    /**
     * @param method A method
     * @param target {@link TypeAnnotation.TargetType#METHOD_RETURN} or {@link TypeAnnotation.TargetType#METHOD_FORMAL_PARAMETER}
     * @param parameter The index of the parameter, -1 for what the method returns
     * @return What may be null inside its type
     */
    static Inside inside(MethodModel method, TypeAnnotation.TargetType target, int parameter) {
        return Inside.of(typeAnnotations(method).filter(annotation -> {
            TypeAnnotation.TargetInfo info = annotation.targetInfo();
            return info.targetType() == target
                && (!(info instanceof TypeAnnotation.FormalParameterTarget formal) || formal.formalParameterIndex() == parameter);
        }));
    }

    /**
     * @param field A field
     * @return What may be null inside its type
     */
    static Inside inside(FieldModel field) {
        return Inside.of(typeAnnotations(field).filter(annotation -> annotation.targetInfo().targetType() == TypeAnnotation.TargetType.FIELD));
    }

    /**
     * @param declaring A class or a method
     * @param parameter The index of a type parameter it declares
     * @param bound The index of a bound of the type parameter: 0 for a class, and from 1 for the interfaces
     * @return What may be null inside the bound, itself among it
     */
    static Inside insideBound(AttributedElement declaring, int parameter, int bound) {
        return Inside.of(typeAnnotations(declaring).filter(annotation ->
            annotation.targetInfo() instanceof TypeAnnotation.TypeParameterBoundTarget target
                && target.typeParameterIndex() == parameter && target.boundIndex() == bound));
    }

    private static boolean isNullable(Annotation annotation) {
        return annotation.className().stringValue().endsWith(NULLABLE);
    }

    private static Stream<TypeAnnotation> typeAnnotations(AttributedElement element) {
        return Stream.concat(
            element.findAttribute(Attributes.runtimeVisibleTypeAnnotations()).map(a -> a.annotations()).orElse(List.of()).stream(),
            element.findAttribute(Attributes.runtimeInvisibleTypeAnnotations()).map(a -> a.annotations()).orElse(List.of()).stream());
    }

    private static Stream<Annotation> declarationAnnotations(AttributedElement element) {
        return Stream.concat(
            element.findAttribute(Attributes.runtimeVisibleAnnotations()).map(a -> a.annotations()).orElse(List.of()).stream(),
            element.findAttribute(Attributes.runtimeInvisibleAnnotations()).map(a -> a.annotations()).orElse(List.of()).stream());
    }

    /**
     * What may be null inside a type: the {@code String} of {@code CompletionStage<@Nullable String>}, or of
     * {@code @Nullable String[]}. It is asked for a part of the type, step by step, as the type is read.
     *
     * @param paths Where the annotations are, from the part that this is of
     */
    record Inside(List<List<TypeAnnotation.TypePathComponent>> paths) {

        /** Nothing is null. */
        static final Inside NOTHING = new Inside(List.of());

        private static Inside of(Stream<TypeAnnotation> annotations) {
            return of(annotations.filter(annotation -> isNullable(annotation.annotation())).map(TypeAnnotation::targetPath).toList());
        }

        private static Inside of(List<List<TypeAnnotation.TypePathComponent>> paths) {
            return paths.isEmpty() ? NOTHING : new Inside(paths);
        }

        /**
         * @return Whether the part itself may be null
         */
        boolean itself() {
            return paths.stream().anyMatch(List::isEmpty);
        }

        /**
         * What may be null inside an inner class, which is reached through the classes it is an inner class of:
         * {@code Outer<@Nullable String>.Inner<Integer>} says nothing of the argument of {@code Inner}.
         *
         * @param depth Of how many classes, one inside the other, the class is an inner one
         * @return What may be null inside of it, itself among it
         */
        Inside ofInner(int depth) {
            if (paths.isEmpty()) {
                return this;
            }
            return of(paths.stream()
                .filter(path -> path.stream().takeWhile(step -> step.typePathKind() == TypeAnnotation.TypePathComponent.Kind.INNER_TYPE).count() == depth)
                .map(path -> path.subList(depth, path.size()))
                .toList());
        }

        /**
         * @param index The index of a type argument
         * @return What may be null inside of it
         */
        Inside argument(int index) {
            return step(TypeAnnotation.TypePathComponent.Kind.TYPE_ARGUMENT, index);
        }

        /**
         * @return What may be null inside the bound of a wildcard
         */
        Inside bound() {
            return step(TypeAnnotation.TypePathComponent.Kind.WILDCARD, 0);
        }

        /**
         * @return What may be null inside what an array holds
         */
        Inside component() {
            return step(TypeAnnotation.TypePathComponent.Kind.ARRAY, 0);
        }

        private Inside step(TypeAnnotation.TypePathComponent.Kind kind, int index) {
            if (paths.isEmpty()) {
                return this;
            }
            return of(paths.stream()
                .filter(path -> !path.isEmpty() && path.getFirst().typePathKind() == kind && path.getFirst().typeArgumentIndex() == index)
                .map(path -> path.subList(1, path.size()))
                .toList());
        }
    }
}
