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
import java.util.ArrayList;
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
        return lookup(methodElement.getOwningType(), methodElement.getDeclaringType(), List.of(method, parameter), false);
    }

    @Override
    protected AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookupForField(FieldElement fieldElement, boolean propertyComponent) {
        return lookup(fieldElement.getOwningType(), fieldElement.getDeclaringType(), List.of(getNativeElement(fieldElement)), propertyComponent);
    }

    // What is changed through the type that declares a member is seen through every type that inherits it, and what is
    // changed through one of those through that type alone, as for Java
    private AbstractAnnotationMetadataBuilder.CachedAnnotationMetadata lookup(ClassElement owningType, ClassElement declaringType, List<Element> member, boolean ofOwner) {
        Element owner = getNativeElement(owningType);
        Element declaring = getNativeElement(declaringType);
        return metadataBuilder.lookupOrBuildForOwner(key(declaring, member), new OwnerKey(key(owner, member)), member.get(member.size() - 1),
            ofOwner || !owner.equals(declaring));
    }

    private static Key key(Element type, List<Element> member) {
        List<Element> path = new ArrayList<>();
        path.add(type);
        path.addAll(member);
        return new Key(path);
    }

    // The Java elements of a TypeScript declaration, from its class down to the declaration itself
    private record Key(List<Element> path) {
    }

    // The key of what is changed of a declaration through a type that inherits it
    private record OwnerKey(Key key) {
    }
}
