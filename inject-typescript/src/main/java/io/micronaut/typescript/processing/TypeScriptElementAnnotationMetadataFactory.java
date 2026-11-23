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

import io.micronaut.annotation.processing.visitor.ElementProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.annotation.AbstractAnnotationMetadataBuilder;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.AbstractElementAnnotationMetadataFactory;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import java.util.List;

/**
 * Finds the annotation metadata of TypeScript elements. An element is addressed by the Java element that stands for
 * it, under a key of its own: the Java processors of the same compilation see that Java element too, without the
 * decorators, and must not share what they compute for it.
 */
@Internal
final class TypeScriptElementAnnotationMetadataFactory extends AbstractElementAnnotationMetadataFactory<Element, AnnotationMirror> {

    private final ElementAnnotationMetadataFactory javaFactory;

    TypeScriptElementAnnotationMetadataFactory(boolean readOnly, TypeScriptAnnotationMetadataBuilder metadataBuilder, ElementAnnotationMetadataFactory javaFactory) {
        super(readOnly, metadataBuilder);
        this.javaFactory = javaFactory;
    }

    @Override
    public ElementAnnotationMetadataFactory readOnly() {
        return new TypeScriptElementAnnotationMetadataFactory(true, (TypeScriptAnnotationMetadataBuilder) metadataBuilder, javaFactory.readOnly());
    }

    @Override
    public ElementAnnotationMetadata build(io.micronaut.inject.ast.Element element) {
        // a Java type that a TypeScript type refers to keeps the metadata Java gives it
        return element instanceof AbstractTypeScriptElement ? super.build(element) : javaFactory.build(element);
    }

    @Override
    protected Element getNativeElement(io.micronaut.inject.ast.Element element) {
        Element stub = element instanceof ElementProvider provider ? provider.element() : null;
        if (stub == null) {
            throw new IllegalStateException("No Java element stands for " + element);
        }
        return stub;
    }

    @Override
    protected AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookupForClass(ClassElement classElement) {
        Element type = getNativeElement(classElement);
        return metadataBuilder.lookupOrBuild(new Key(List.of(type)), type);
    }

    @Override
    protected AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookupForMethod(MethodElement methodElement) {
        Element method = getNativeElement(methodElement);
        return metadataBuilder.lookupOrBuild(new Key(List.of(getNativeElement(methodElement.getOwningType()), method)), method);
    }

    @Override
    protected AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookupForParameter(ParameterElement parameterElement) {
        MethodElement methodElement = parameterElement.getMethodElement();
        Element parameter = getNativeElement(parameterElement);
        Element method = getNativeElement(methodElement);
        Element owning = getNativeElement(methodElement.getOwningType());
        Element declaring = getNativeElement(methodElement.getDeclaringType());
        return metadataBuilder.lookupOrBuildForOwner(new Key(List.of(declaring, method, parameter)), new OwnerKey(List.of(owning, method, parameter)), parameter,
            !owning.equals(declaring));
    }

    @Override
    protected AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookupForField(FieldElement fieldElement, boolean propertyComponent) {
        Element field = getNativeElement(fieldElement);
        Element owning = getNativeElement(fieldElement.getOwningType());
        Element declaring = getNativeElement(fieldElement.getDeclaringType());
        return metadataBuilder.lookupOrBuildForOwner(new Key(List.of(declaring, field)), new OwnerKey(List.of(owning, field)), field,
            propertyComponent || !owning.equals(declaring));
    }

    // The Java elements of a TypeScript declaration, from its class down to the declaration itself
    private record Key(List<Element> path) {
    }

    // The same of what a visitor changed through one class that inherits the declaration
    private record OwnerKey(List<Element> path) {
    }
}
