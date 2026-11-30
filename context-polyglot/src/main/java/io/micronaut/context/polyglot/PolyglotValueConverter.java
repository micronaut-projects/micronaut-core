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
package io.micronaut.context.polyglot;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.annotation.UsedByGeneratedCode;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * Converts a value of a guest language to a Java value. The conversion runs where the value can be read: for a
 * language whose contexts are confined to a thread, on that thread.
 *
 * @param <T> The Java type
 * @since 5.4.0
 */
@FunctionalInterface
@Experimental
@UsedByGeneratedCode
public interface PolyglotValueConverter<T> {

    /**
     * Converts the given value.
     *
     * @param value The value of the guest language
     * @return The Java value, which may be {@code null} where the guest value is none, as {@code null} and
     *     {@code undefined} of JavaScript are. A language whose conversions never give {@code null} says so where it
     *     overrides this method.
     */
    @Nullable T convert(Value value);
}
