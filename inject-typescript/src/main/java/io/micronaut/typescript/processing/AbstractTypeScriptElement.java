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
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.annotation.AbstractAnnotationElement;

/**
 * An element of a TypeScript source. Its annotations are the decorators of the declaration; the Java element that
 * stands for the declaration in the compilation is where the classes written for it originate from.
 */
@Internal
abstract class AbstractTypeScriptElement extends AbstractAnnotationElement implements ElementProvider {

    protected final TypeScriptProcessingEnvironment environment;

    protected AbstractTypeScriptElement(TypeScriptProcessingEnvironment environment) {
        super(environment.metadataFactory());
        this.environment = environment;
    }

    /**
     * @return A copy that computes its own annotation metadata
     */
    protected abstract AbstractTypeScriptElement copyThis();

    /**
     * @param annotationMetadata The metadata of the copy
     * @return A copy with the given metadata in place of the decorators
     */
    protected final AbstractTypeScriptElement copyWith(AnnotationMetadata annotationMetadata) {
        AbstractTypeScriptElement copy = copyThis();
        copy.presetAnnotationMetadata = annotationMetadata;
        return copy;
    }

    @Override
    public boolean isPublic() {
        return true;
    }

    @Override
    public boolean isProtected() {
        return false;
    }

    @Override
    public String toString() {
        return getName();
    }
}
