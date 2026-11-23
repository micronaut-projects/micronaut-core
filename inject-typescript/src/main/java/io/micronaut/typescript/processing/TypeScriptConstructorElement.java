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

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;

import javax.lang.model.element.ExecutableElement;

/**
 * The constructor of a TypeScript class.
 */
@Internal
final class TypeScriptConstructorElement extends TypeScriptMethodElement implements ConstructorElement {

    TypeScriptConstructorElement(TypeScriptProcessingEnvironment environment, Member member, TypeScriptClassElement declaringType) {
        super(environment, member, declaringType, declaringType);
    }

    @Override
    public String getName() {
        return "<init>";
    }

    @Override
    public boolean isStatic() {
        return false;
    }

    @Override
    public boolean isAbstract() {
        return false;
    }

    @Override
    public ClassElement getReturnType() {
        return declaringType;
    }

    @Override
    public ClassElement getGenericReturnType() {
        return declaringType;
    }

    @Override
    public ExecutableElement element() {
        return environment.stubs().constructor(member.owner(), member.method().parameters().size());
    }

    @Override
    protected TypeScriptConstructorElement copyThis() {
        return new TypeScriptConstructorElement(environment, member, declaringType);
    }
}
