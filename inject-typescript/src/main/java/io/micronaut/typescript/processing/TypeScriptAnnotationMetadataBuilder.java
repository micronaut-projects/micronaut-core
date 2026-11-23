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

import io.micronaut.annotation.processing.JavaAnnotationMetadataBuilder;
import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.AnnotationMapper;
import io.micronaut.inject.annotation.AnnotationRemapper;
import io.micronaut.inject.annotation.AnnotationTransformer;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;

import org.jspecify.annotations.Nullable;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.util.ElementFilter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

/**
 * Builds annotation metadata from decorators. A TypeScript declaration is addressed by the Java element that stands
 * for it, and reports the decorators of its source as its annotations; everything above that (the annotation types,
 * their stereotypes, what a supertype or an overridden method contributes) is read as for Java.
 */
@Internal
final class TypeScriptAnnotationMetadataBuilder extends JavaAnnotationMetadataBuilder {

    private final TypeScriptStubs stubs;
    private final TypeScriptProcessingExtensions extensions;
    private final DecoratorMirrors mirrors;
    private final JavaVisitorContext visitorContext;
    private final Map<Element, List<AnnotationMirror>> annotations = new HashMap<>();

    TypeScriptAnnotationMetadataBuilder(JavaVisitorContext java, TypeScriptStubs stubs, TypeScriptProcessingExtensions extensions) {
        super(java.getElements(), java.getMessager(), java.getModelUtils(), java.getNativeElementsHelper(), java);
        this.stubs = stubs;
        this.visitorContext = java;
        this.extensions = extensions;
        this.mirrors = new DecoratorMirrors(java.getElements(), java.getTypes());
    }

    @Override
    @SuppressWarnings("unchecked")
    protected <K extends java.lang.annotation.Annotation> List<AnnotationMapper<K>> getAnnotationMappers(String annotationName) {
        return with(super.<K>getAnnotationMappers(annotationName), (List<AnnotationMapper<K>>) (List<?>) extensions.mappers(annotationName));
    }

    @Override
    @SuppressWarnings("unchecked")
    protected <K extends java.lang.annotation.Annotation> List<AnnotationTransformer<K>> getAnnotationTransformers(String annotationName) {
        return with(super.<K>getAnnotationTransformers(annotationName), (List<AnnotationTransformer<K>>) (List<?>) extensions.transformers(annotationName));
    }

    @Override
    protected List<AnnotationRemapper> getAnnotationRemappers(String packageName) {
        return with(super.getAnnotationRemappers(packageName), extensions.remappers(packageName));
    }

    /**
     * What the mappers of the build add to a declaration that carries a decorator. It is asked before the Java types
     * are written, so a mapper is given the members that are plain values and no others.
     *
     * @param decorator A decorator of a Java annotation
     * @param declared The annotation as a TypeScript source declares it, or null if it is of Java
     * @return The annotations it is mapped to, by their names alone
     */
    List<Annotation> mapped(Annotation decorator, @Nullable Type declared) {
        List<AnnotationMapper<java.lang.annotation.Annotation>> mappers = getAnnotationMappers(decorator.name());
        if (mappers == null || mappers.isEmpty()) {
            return List.of();
        }
        Map<CharSequence, Object> members = new HashMap<>();
        decorator.members().forEach((name, value) -> addPlain(members, name, value));
        Map<CharSequence, Object> defaults = new HashMap<>();
        if (declared != null) {
            declared.memberDefaults().forEach((name, value) -> addPlain(defaults, name, value));
        } else {
            TypeElement java = visitorContext.getElements().getTypeElement(decorator.name().replace('$', '.'));
            for (ExecutableElement member : java == null ? List.<ExecutableElement>of() : ElementFilter.methodsIn(java.getEnclosedElements())) {
                if (member.getDefaultValue() != null) {
                    addPlain(defaults, member.getSimpleName().toString(), member.getDefaultValue().getValue());
                }
            }
        }
        List<Annotation> added = new ArrayList<>();
        for (AnnotationMapper<java.lang.annotation.Annotation> mapper : mappers) {
            try {
                mapper.map(new AnnotationValue<>(decorator.name(), members, defaults), visitorContext).forEach(value -> added.add(new Annotation(value.getAnnotationName(), Map.of())));
            } catch (RuntimeException e) {
                // it needs a member of another kind: it is asked again once the Java types are there
                continue;
            }
        }
        return added;
    }

    private static void addPlain(Map<CharSequence, Object> members, String name, Object value) {
        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
            members.put(name, value);
        }
    }

    private static <T> List<T> with(@Nullable List<T> registered, List<T> added) {
        if (added.isEmpty() || registered == null) {
            return registered == null ? added : registered;
        }
        List<T> all = new ArrayList<>(registered);
        all.addAll(added);
        return all;
    }

    @Override
    protected List<? extends AnnotationMirror> getAnnotationsForType(Element element) {
        List<Annotation> decorators = stubs.decorators(element);
        if (decorators == null) {
            return super.getAnnotationsForType(element);
        }
        return annotations.computeIfAbsent(element, ignored -> mirrors.mirrors(decorators));
    }

    /**
     * @param position Gives the place of a declaration in the sources by the name of its type and of the member
     * @return What is wrong with the decorators that give a member of an annotation a value it cannot have
     */
    List<String> invalidDecorators(BiFunction<String, @Nullable String, @Nullable String> position) {
        List<String> invalid = new ArrayList<>();
        stubs.decorators().forEach((element, decorators) -> {
            try {
                getAnnotationsForType(element);
            } catch (IllegalStateException e) {
                Element declaration = element;
                while (declaration.getKind() == ElementKind.PARAMETER) {
                    declaration = Objects.requireNonNull(declaration.getEnclosingElement());
                }
                String place = declaration instanceof TypeElement type ? position.apply(type.getQualifiedName().toString(), null)
                    : position.apply(String.valueOf(declaration.getEnclosingElement()), declaration.getKind() == ElementKind.CONSTRUCTOR ? "constructor"
                        : declaration.getSimpleName().toString());
                invalid.add(place == null ? e.getMessage() : place + ": " + e.getMessage());
            }
        });
        return invalid;
    }

    @Override
    public boolean hasAnnotation(Element element, String annotation) {
        List<Annotation> decorators = stubs.decorators(element);
        if (decorators == null) {
            return super.hasAnnotation(element, annotation);
        }
        return decorators.stream().anyMatch(decorator -> decorator.name().equals(annotation));
    }

    @Override
    protected boolean hasAnnotations(Element element) {
        List<Annotation> decorators = stubs.decorators(element);
        return decorators == null ? super.hasAnnotations(element) : !decorators.isEmpty();
    }

    @Override
    protected void postProcess(MutableAnnotationMetadata annotationMetadata, Element element) {
        super.postProcess(annotationMetadata, element);
        // `string | null` says what @Nullable says in Java
        if (stubs.isNullable(element) && !annotationMetadata.hasDeclaredStereotype(AnnotationUtil.NON_NULL)
            && !annotationMetadata.hasDeclaredStereotype(AnnotationUtil.NULLABLE)) {
            annotationMetadata.addDeclaredAnnotation(AnnotationUtil.NULLABLE, Map.of());
        }
    }
}
