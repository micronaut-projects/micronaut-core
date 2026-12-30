/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.core.type;

import io.micronaut.core.annotation.AnnotationMetadataProvider;
import java.util.Optional;

/**
 * Interface that implementors can hook into to control the logic of methods like {@link Argument#isReactive()}.
 *
 * @author graemerocher
 * @since 2.4.0
 */
public interface TypeInformationProvider {
    /**
     * Returns whether the annotation metadata specifies the type as single.
     * @param annotationMetadataProvider The annotation metadata provider
     * @return True if it does
     */
    default boolean isSpecifiedSingle(AnnotationMetadataProvider annotationMetadataProvider) {
        return false;
    }

    /**
     * does the given type represent a type that emits a single item.
     * @param type True if it does
     * @return True if it is single
     */
    default boolean isSingle(Class<?> type) {
        return false;
    }

    /**
     * does the type represent a reactive type.
     * @param type The type
     * @return True if it is reactive
     */
    default boolean isReactive(Class<?> type) {
        return false;
    }

    /**
     * Does the type represent the result of an asynchronous operation, as
     * {@link java.util.concurrent.CompletionStage} does. That type and its subtypes are
     * asynchronous without a provider.
     *
     * <p>A module that returns {@code true} for a type of a library or language also has to
     * register a {@link io.micronaut.core.convert.TypeConverter} from that type to
     * {@code CompletionStage} and one back. Methods that return the type are then treated as
     * methods that return a {@code CompletionStage}, for example by
     * {@code io.micronaut.aop.InterceptedMethod}. This takes precedence for a type that is
     * {@link #isReactive(Class) reactive} too.</p>
     *
     * <p>A provider has to return {@code true} for the subtypes of its type too, as the subtypes
     * of {@code CompletionStage} are asynchronous. A method with advice can only return a subtype
     * if there is a converter from {@code CompletionStage} to it. The stages that values are
     * converted to have to support {@code toCompletableFuture()}.</p>
     *
     * <p>The checks of {@code @Async} and filter methods at compile time ask the providers on the
     * classpath of the annotation processor, where the module has to be as well. A type that is
     * compiled has no class to ask them about: it is asynchronous if one of its supertypes is.</p>
     *
     * @param type The type
     * @return True if it is asynchronous
     * @see TypeInformation#isAsync()
     * @since 5.4.0
     */
    default boolean isAsync(Class<?> type) {
        return false;
    }

    /**
     * does the type represent a completable type.
     * @param type The type
     * @return True if it is completable
     */
    default boolean isCompletable(Class<?> type) {
        return false;
    }

    /**
     * Does the type represent a wrapper type.
     * @param type The type
     * @return True if it is a wrapper type
     * @see TypeInformation#isWrapperType()
     */
    default boolean isWrapperType(Class<?> type) {
        return type == Optional.class;
    }
}
