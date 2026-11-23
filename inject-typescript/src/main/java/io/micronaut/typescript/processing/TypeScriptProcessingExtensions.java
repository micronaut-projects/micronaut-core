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
import io.micronaut.inject.annotation.AnnotationMapper;
import io.micronaut.inject.annotation.AnnotationRemapper;
import io.micronaut.inject.annotation.AnnotationTransformer;
import io.micronaut.inject.visitor.TypeElementVisitor;

import java.util.Collection;
import java.util.List;

/**
 * What a compilation has beside what the class path of the build registers: the visitors, the mappers, the transformers
 * and the remappers of a specification.
 */
@Internal
public interface TypeScriptProcessingExtensions {

    /**
     * Nothing beside what the class path registers.
     */
    TypeScriptProcessingExtensions NONE = new TypeScriptProcessingExtensions() { };

    /**
     * @return The visitors
     */
    default Collection<TypeElementVisitor<?, ?>> visitors() {
        return List.of();
    }

    /**
     * @param annotation The name of an annotation
     * @return Its mappers
     */
    default List<AnnotationMapper<?>> mappers(String annotation) {
        return List.of();
    }

    /**
     * @param annotation The name of an annotation
     * @return Its transformers
     */
    default List<AnnotationTransformer<?>> transformers(String annotation) {
        return List.of();
    }

    /**
     * @param packageName The name of a package of annotations
     * @return Its remappers
     */
    default List<AnnotationRemapper> remappers(String packageName) {
        return List.of();
    }
}
