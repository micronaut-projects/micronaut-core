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
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.annotation.PropertyElementAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;

import javax.lang.model.element.Element;
import java.util.Optional;

/**
 * A property that one method is the accessor of: a getter of an interface the configuration is bound to, which the
 * framework provides as Java declares one on an interface, or a method a builder is given a value by. Its annotations
 * are the decorators of the method.
 */
@Internal
final class TypeScriptAccessorPropertyElement extends AbstractTypeScriptElement implements PropertyElement {

    private final TypeScriptMethodElement accessor;
    private final boolean writer;
    private final String name;
    private final PropertyElementAnnotationMetadata annotationMetadata;

    TypeScriptAccessorPropertyElement(TypeScriptProcessingEnvironment environment, TypeScriptMethodElement accessor, boolean writer, String name) {
        super(environment);
        this.accessor = accessor;
        this.writer = writer;
        this.name = name;
        this.annotationMetadata = new PropertyElementAnnotationMetadata(this, writer ? null : accessor, writer ? accessor : null, null, null, null, false);
    }

    /**
     * @param method A method of a class
     * @param prefixes What the names of getters start with
     * @return Whether it reads a property: a getter that takes nothing and returns something
     */
    static boolean isGetter(Method method, String[] prefixes) {
        return !method.isStatic() && method.parameters().isEmpty() && !method.returnType().name().equals("void")
            && NameUtils.isReaderName(method.name(), prefixes);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Method getNativeType() {
        return accessor.getNativeType();
    }

    @Override
    public ClassElement getType() {
        if (writer) {
            ParameterElement[] parameters = accessor.getParameters();
            return parameters.length == 0 ? PrimitiveElement.BOOLEAN : parameters[0].getType();
        }
        return accessor.getReturnType();
    }

    @Override
    public ClassElement getGenericType() {
        if (writer) {
            // what the parameter of the writer is declared with, with its type arguments
            ParameterElement[] parameters = accessor.getParameters();
            return parameters.length == 0 ? PrimitiveElement.BOOLEAN : parameters[0].getGenericType();
        }
        return accessor.getGenericReturnType();
    }

    // the documentation of the property is that of its accessor, as a getter of Java has it
    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        return accessor.getDocumentation(parseContent);
    }

    @Override
    public ClassElement getDeclaringType() {
        return accessor.getDeclaringType();
    }

    @Override
    public ClassElement getOwningType() {
        return accessor.getOwningType();
    }

    @Override
    public Optional<FieldElement> getField() {
        return Optional.empty();
    }

    @Override
    public Optional<MethodElement> getReadMethod() {
        return writer ? Optional.empty() : Optional.of(accessor);
    }

    @Override
    public Optional<MethodElement> getWriteMethod() {
        return writer ? Optional.of(accessor) : Optional.empty();
    }

    @Override
    public AccessKind getReadAccessKind() {
        return AccessKind.METHOD;
    }

    @Override
    public AccessKind getWriteAccessKind() {
        return AccessKind.METHOD;
    }

    @Override
    public boolean isReadOnly() {
        return !writer;
    }

    @Override
    public ElementAnnotationMetadata getElementAnnotationMetadata() {
        return presetAnnotationMetadata != null ? super.getElementAnnotationMetadata() : annotationMetadata;
    }

    @Override
    public MutableAnnotationMetadataDelegate<?> getAnnotationMetadataToWrite() {
        return getElementAnnotationMetadata();
    }

    @Override
    public AnnotationMetadata getAnnotationMetadata() {
        return getElementAnnotationMetadata();
    }

    @Override
    public Element element() {
        return accessor.element();
    }

    @Override
    protected TypeScriptAccessorPropertyElement copyThis() {
        return new TypeScriptAccessorPropertyElement(environment, accessor, writer, name);
    }

    @Override
    public PropertyElement withAnnotationMetadata(AnnotationMetadata metadata) {
        return (PropertyElement) copyWith(metadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptAccessorPropertyElement property && property.writer == writer && property.accessor.equals(accessor);
    }

    @Override
    public int hashCode() {
        return accessor.hashCode();
    }
}
