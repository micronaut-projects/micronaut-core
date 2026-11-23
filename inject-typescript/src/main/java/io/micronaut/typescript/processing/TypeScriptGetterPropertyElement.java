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
import io.micronaut.typescript.compiler.TypeScriptModel.Method;

import javax.lang.model.element.Element;
import java.util.Optional;

/**
 * A property of an interface the configuration is bound to: a getter the framework provides, as Java declares one
 * on an interface. Its annotations are the decorators of the getter.
 */
@Internal
final class TypeScriptGetterPropertyElement extends AbstractTypeScriptElement implements PropertyElement {

    private final TypeScriptMethodElement readMethod;
    private final String name;
    private final PropertyElementAnnotationMetadata annotationMetadata;

    TypeScriptGetterPropertyElement(TypeScriptProcessingEnvironment environment, TypeScriptMethodElement readMethod, String name) {
        super(environment);
        this.readMethod = readMethod;
        this.name = name;
        this.annotationMetadata = new PropertyElementAnnotationMetadata(this, readMethod, null, null, null, null, false);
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
        return readMethod.getNativeType();
    }

    @Override
    public ClassElement getType() {
        return readMethod.getReturnType();
    }

    @Override
    public ClassElement getGenericType() {
        return readMethod.getGenericReturnType();
    }

    @Override
    public ClassElement getDeclaringType() {
        return readMethod.getDeclaringType();
    }

    @Override
    public ClassElement getOwningType() {
        return readMethod.getOwningType();
    }

    @Override
    public Optional<FieldElement> getField() {
        return Optional.empty();
    }

    @Override
    public Optional<MethodElement> getReadMethod() {
        return Optional.of(readMethod);
    }

    @Override
    public Optional<MethodElement> getWriteMethod() {
        return Optional.empty();
    }

    @Override
    public AccessKind getReadAccessKind() {
        return AccessKind.METHOD;
    }

    @Override
    public boolean isReadOnly() {
        return true;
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
        return readMethod.element();
    }

    @Override
    protected TypeScriptGetterPropertyElement copyThis() {
        return new TypeScriptGetterPropertyElement(environment, readMethod, name);
    }

    @Override
    public PropertyElement withAnnotationMetadata(AnnotationMetadata metadata) {
        return (PropertyElement) copyWith(metadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptGetterPropertyElement property && property.readMethod.equals(readMethod);
    }

    @Override
    public int hashCode() {
        return readMethod.hashCode();
    }
}
