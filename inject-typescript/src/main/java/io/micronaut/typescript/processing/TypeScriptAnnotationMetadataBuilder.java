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
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptModel.Annotation;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds annotation metadata from decorators. A TypeScript declaration is addressed by the Java element that stands
 * for it, and reports the decorators of its source as its annotations; everything above that (the annotation types,
 * their stereotypes, what a supertype or an overridden method contributes) is read as for Java.
 */
@Internal
final class TypeScriptAnnotationMetadataBuilder extends JavaAnnotationMetadataBuilder {

    private final TypeScriptStubs stubs;
    private final DecoratorMirrors mirrors;
    private final Map<Element, List<AnnotationMirror>> annotations = new HashMap<>();

    TypeScriptAnnotationMetadataBuilder(JavaVisitorContext java, TypeScriptStubs stubs) {
        super(java.getElements(), java.getMessager(), java.getModelUtils(), java.getNativeElementsHelper(), java);
        this.stubs = stubs;
        this.mirrors = new DecoratorMirrors(java.getElements(), java.getTypes());
    }

    @Override
    protected List<? extends AnnotationMirror> getAnnotationsForType(Element element) {
        List<Annotation> decorators = stubs.decorators(element);
        if (decorators == null) {
            return super.getAnnotationsForType(element);
        }
        return annotations.computeIfAbsent(element, ignored -> mirrors.mirrors(decorators));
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
