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
package io.micronaut.core.execution;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletionStage;

/**
 * Reads the values of the types that are {@link io.micronaut.core.type.TypeInformation#isAsync()
 * asynchronous}.
 *
 * @since 5.4.0
 */
@Internal
public final class CompletionStages {

    private CompletionStages() {
    }

    /**
     * The value of an asynchronous type as a {@link CompletionStage}: the value itself if it is
     * one, and otherwise what the converter of its type makes of it.
     *
     * @param conversionService The conversion service
     * @param value             The value
     * @param <T>               The type the stage completes with
     * @return The stage
     * @throws IllegalStateException if the value is {@code null} or no converter accepts it
     * @see io.micronaut.core.type.TypeInformationProvider#isAsync(Class)
     */
    @SuppressWarnings("unchecked")
    public static <T extends @Nullable Object> CompletionStage<T> from(ConversionService conversionService, @Nullable Object value) {
        if (value instanceof CompletionStage<?> stage) {
            return (CompletionStage<T>) stage;
        }
        if (value != null) {
            CompletionStage<T> converted = conversionService.convert(value, CompletionStage.class).orElse(null);
            if (converted != null) {
                return converted;
            }
        }
        throw new IllegalStateException("Cannot convert " + value + " to 'java.util.concurrent.CompletionStage'");
    }
}
