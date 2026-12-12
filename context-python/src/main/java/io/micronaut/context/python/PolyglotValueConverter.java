/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.context.python;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Value;

/**
 * Converts a polyglot value to a generated Java wrapper type.
 *
 * @param <T> The converted type
 */
@Internal
@FunctionalInterface
@Experimental
public interface PolyglotValueConverter<T> extends io.micronaut.context.polyglot.PolyglotValueConverter<T> { // NOSONAR the Python name of the shared interface, which generated code and applications use

    /**
     * Convert the supplied value.
     *
     * @param value The source value
     * @return The converted value
     */
    @Override
    T convert(Value value);
}
