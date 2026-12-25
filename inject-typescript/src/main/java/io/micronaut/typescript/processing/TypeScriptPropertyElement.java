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
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata;
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate;
import io.micronaut.inject.ast.annotation.PropertyElementAnnotationMetadata;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Method;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;
import io.micronaut.typescript.processing.TypeScriptFieldElement.FieldMember;
import io.micronaut.typescript.processing.TypeScriptMethodElement.Member;

import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Element;
import java.util.List;
import java.util.Optional;

/**
 * A property of a TypeScript class whose objects are data: a field that is neither private nor static. Java reads and
 * writes it through the accessors the Java type of the class has for it, and its annotations are the decorators of
 * the field.
 */
@Internal
final class TypeScriptPropertyElement extends AbstractTypeScriptElement implements PropertyElement {

    private final FieldMember member;
    private final TypeScriptClassElement declaringType;
    private final ClassElement owningType;
    private final TypeScriptFieldElement field;
    private final TypeScriptMethodElement readMethod;
    private final @Nullable TypeScriptMethodElement writeMethod;
    private final PropertyElementAnnotationMetadata annotationMetadata;

    TypeScriptPropertyElement(TypeScriptProcessingEnvironment environment, FieldMember member, TypeScriptClassElement declaringType, ClassElement owningType) {
        super(environment);
        this.member = member;
        this.declaringType = declaringType;
        this.owningType = owningType;
        this.field = new TypeScriptFieldElement(environment, member, declaringType, owningType);
        this.readMethod = new TypeScriptMethodElement(environment, new Member(member.owner(), getter(member.field()), false), declaringType, owningType);
        // a property the class declares readonly is set by its constructor alone, in Java as in TypeScript
        this.writeMethod = member.field().readonly() ? null
            : new TypeScriptMethodElement(environment, new Member(member.owner(), setter(member.field()), false), declaringType, owningType);
        this.annotationMetadata = new PropertyElementAnnotationMetadata(this, readMethod, writeMethod, field, null, null, false);
    }

    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        return field.getDocumentation(parseContent);
    }

    /**
     * @param field A field
     * @return The method of the Java type that reads it
     */
    static Method getter(Field field) {
        TypeReference type = field.type();
        boolean flag = type.name().equals("boolean") && !type.nullable();
        String name = NameUtils.getterNameFor(TypeScriptStubs.accessorName(field), flag);
        // the class of an object is what getClass() returns, whatever it has a property for
        return new Method(name.equals("getClass") ? "getClass_" : name, false, false, List.of(), List.of(), type, List.of());
    }

    /**
     * @param field A field
     * @return The method of the Java type that writes it
     */
    static Method setter(Field field) {
        return new Method(NameUtils.setterNameFor(TypeScriptStubs.accessorName(field)), false, false, List.of(), List.of(new Parameter(field.name(), field.type(), List.of())), TypeReference.VOID, List.of());
    }

    @Override
    public String getName() {
        return member.field().name();
    }

    @Override
    public Field getNativeType() {
        return member.field();
    }

    @Override
    public ClassElement getType() {
        return field.getGenericType();
    }

    @Override
    public ClassElement getGenericType() {
        return field.getGenericType();
    }

    @Override
    public ClassElement getDeclaringType() {
        return declaringType;
    }

    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    @Override
    public Optional<FieldElement> getField() {
        return Optional.of(field);
    }

    @Override
    public Optional<MethodElement> getReadMethod() {
        return Optional.of(readMethod);
    }

    @Override
    public Optional<MethodElement> getWriteMethod() {
        return Optional.ofNullable(writeMethod);
    }

    @Override
    public boolean isReadOnly() {
        return writeMethod == null;
    }

    // The annotations of the property are those of its field and accessors together, unless a copy was given its own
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
        return field.element();
    }

    @Override
    protected TypeScriptPropertyElement copyThis() {
        return new TypeScriptPropertyElement(environment, member, declaringType, owningType);
    }

    @Override
    public PropertyElement withAnnotationMetadata(AnnotationMetadata metadata) {
        return (PropertyElement) copyWith(metadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptPropertyElement property && property.member.equals(member) && property.owningType.getName().equals(owningType.getName());
    }

    @Override
    public int hashCode() {
        return member.hashCode();
    }
}
