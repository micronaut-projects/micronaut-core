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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.typescript.compiler.TypeScriptModel.Parameter;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Element;
import java.util.Optional;

/**
 * A parameter of a TypeScript method or constructor.
 */
@Internal
final class TypeScriptParameterElement extends AbstractTypeScriptElement implements ParameterElement {

    private final TypeScriptMethodElement method;
    private final Parameter parameter;
    private final int index;
    // the type of the parameter of the Java method the method implements, which is what Java takes for an override
    private final @Nullable ClassElement javaType;
    // and that type as the owning type of the method binds its type variables
    private final @Nullable ClassElement ownedJavaType;

    TypeScriptParameterElement(TypeScriptProcessingEnvironment environment, TypeScriptMethodElement method, Parameter parameter, int index,
                               @Nullable ClassElement javaType, @Nullable ClassElement ownedJavaType) {
        super(environment);
        this.method = method;
        this.parameter = parameter;
        this.index = index;
        this.javaType = javaType;
        this.ownedJavaType = ownedJavaType;
    }

    @Override
    public String getName() {
        return parameter.name();
    }

    @Override
    public ClassElement getType() {
        return environment.typeOf(javaType != null ? javaType : environment.resolveDeclared(parameter.type(), method.declaredVariables(), method.implementsTypeVariable(index)),
            typeUseName());
    }

    @Override
    public ClassElement getGenericType() {
        return environment.typeOf(ownedJavaType != null ? ownedJavaType : environment.resolveDeclared(parameter.type(), method.variables(), method.implementsTypeVariable(index)),
            typeUseName());
    }

    // What the type of the parameter is known by, among the types visitors annotate
    private String typeUseName() {
        return method.typeUseName() + ' ' + index;
    }

    @Override
    public MethodElement getMethodElement() {
        return method;
    }

    // What the comment of the parameter says, or the tag for it in the comment of the method
    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        return Optional.ofNullable(environment.parameterDocumentation(method.member().owner().qualifiedName(),
            method.member().constructor() ? "constructor" : method.member().method().name(), parameter.name()));
    }

    @Override
    public Parameter getNativeType() {
        return parameter;
    }

    @Override
    public Element element() {
        return method.element().getParameters().get(index);
    }

    @Override
    protected TypeScriptParameterElement copyThis() {
        return new TypeScriptParameterElement(environment, method, parameter, index, javaType, ownedJavaType);
    }

    @Override
    public ParameterElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (ParameterElement) copyWith(annotationMetadata);
    }
}
