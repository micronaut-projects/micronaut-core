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
package io.micronaut.ast.groovy.visitor;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.AnnotationValueBuilder;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;

import java.lang.annotation.Annotation;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The getter or setter Groovy generates for a property, before the compiler has added its method node. Each query
 * of the properties of a class builds new accessors, so they are equal by the field of the property, the name and
 * the owning type, as the accessors of a Java property are equal by their method: a visitor handed an accessor can
 * find it among the accessors of the class's bean properties.
 *
 * @author Graeme Rocher
 * @since 5.3.2
 */
@Internal
final class GroovyPropertyAccessorElement implements MethodElement {

    private final MethodElement accessor;
    private final FieldElement field;

    /**
     * @param accessor The synthetic accessor
     * @param field The field of the property
     */
    GroovyPropertyAccessorElement(MethodElement accessor, FieldElement field) {
        this.accessor = accessor;
        this.field = field;
    }

    @Override
    public boolean isSynthetic() {
        return true;
    }

    @Override
    public ClassElement getReturnType() {
        return accessor.getReturnType();
    }

    @Override
    public ClassElement getGenericReturnType() {
        return accessor.getGenericReturnType();
    }

    @Override
    public ParameterElement[] getParameters() {
        return accessor.getParameters();
    }

    @Override
    public MethodElement withParameters(ParameterElement... newParameters) {
        return new GroovyPropertyAccessorElement(accessor.withParameters(newParameters), field);
    }

    @Override
    public MutableAnnotationMetadataDelegate<AnnotationMetadata> getMethodAnnotationMetadata() {
        return accessor.getMethodAnnotationMetadata();
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return accessor.getAnnotationMetadata();
    }

    @Override
    public ClassElement getOwningType() {
        return accessor.getOwningType();
    }

    @Override
    public ClassElement getDeclaringType() {
        return accessor.getDeclaringType();
    }

    @Override
    public String getName() {
        return accessor.getName();
    }

    @Override
    public boolean isPackagePrivate() {
        return accessor.isPackagePrivate();
    }

    @Override
    public boolean isProtected() {
        return accessor.isProtected();
    }

    @Override
    public boolean isPublic() {
        return accessor.isPublic();
    }

    @Override
    public boolean isStatic() {
        return accessor.isStatic();
    }

    @Override
    public boolean isFinal() {
        return accessor.isFinal();
    }

    @Override
    public <T extends Annotation> Element annotate(String annotationType, Consumer<AnnotationValueBuilder<T>> consumer) {
        accessor.annotate(annotationType, consumer);
        return this;
    }

    @Override
    public <T extends Annotation> Element annotate(AnnotationValue<T> annotationValue) {
        accessor.annotate(annotationValue);
        return this;
    }

    @Override
    public Element removeAnnotation(String annotationType) {
        accessor.removeAnnotation(annotationType);
        return this;
    }

    @Override
    public <T extends Annotation> Element removeAnnotationIf(Predicate<AnnotationValue<T>> predicate) {
        accessor.removeAnnotationIf(predicate);
        return this;
    }

    @Override
    public Element removeStereotype(String annotationType) {
        accessor.removeStereotype(annotationType);
        return this;
    }

    @Override
    public Object getNativeType() {
        return accessor.getNativeType();
    }

    @Override
    public MethodElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return new GroovyPropertyAccessorElement(accessor.withAnnotationMetadata(annotationMetadata), field);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof GroovyPropertyAccessorElement that)) {
            return false;
        }
        return getName().equals(that.getName())
            && getParameters().length == that.getParameters().length
            && field.equals(that.field)
            && getOwningType().equals(that.getOwningType());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getName(), field);
    }

    @Override
    public String toString() {
        return accessor.toString();
    }
}
