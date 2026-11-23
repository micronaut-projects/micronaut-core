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
import io.micronaut.inject.ast.ElementModifier;
import io.micronaut.inject.ast.annotation.AbstractAnnotationElement;
import io.micronaut.typescript.compiler.TypeScriptDocumentation;
import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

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
     * @param comment The documentation comment of the declaration, without its markers, or null if it has none
     * @param parseContent Whether only what the comment says before its tags is asked for
     * @return The documentation of the element
     */
    protected final Optional<String> documented(@Nullable String comment, boolean parseContent) {
        if (comment == null) {
            return Optional.empty();
        }
        String text = parseContent ? TypeScriptDocumentation.description(comment) : comment;
        return text.isEmpty() ? Optional.empty() : Optional.of(text);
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

    // The modifiers of the Java declaration: what a class keeps to itself has none, and no element either
    @Override
    public Set<ElementModifier> getModifiers() {
        Set<ElementModifier> modifiers = new HashSet<>();
        if (isPublic()) {
            modifiers.add(ElementModifier.PUBLIC);
        }
        if (isProtected()) {
            modifiers.add(ElementModifier.PROTECTED);
        }
        if (isAbstract()) {
            modifiers.add(ElementModifier.ABSTRACT);
        }
        if (isStatic()) {
            modifiers.add(ElementModifier.STATIC);
        }
        if (isFinal()) {
            modifiers.add(ElementModifier.FINAL);
        }
        return modifiers;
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
