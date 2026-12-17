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
package io.micronaut.json;

import io.micronaut.core.annotation.Experimental;

import java.util.Objects;

/**
 * Restrictions for reading individual JSON values with {@link JsonMapper#cloneWithReadOptions}.
 * A disabled option leaves the corresponding mapper setting in effect.
 *
 * @param maximumNestingDepth Maximum number of open objects and arrays during parsing, counting
 *                            the root container as one. A lower existing limit still applies.
 * @param coercionMode How to handle values whose JSON type differs from the target type
 * @param strictSyntax Disable JSON syntax extensions such as comments and trailing commas
 * @param failOnTrailingTokens Reject additional input after the first value, except whitespace
 *                             and any comments allowed by the parser
 * @since 5.3.3
 */
@Experimental
public record JsonReadOptions(int maximumNestingDepth,
                              CoercionMode coercionMode,
                              boolean strictSyntax,
                              boolean failOnTrailingTokens) {
    /**
     * Create restrictions for a JSON mapper.
     *
     * @throws IllegalArgumentException If the maximum nesting depth is less than one
     * @since 5.3.3
     */
    public JsonReadOptions {
        Objects.requireNonNull(coercionMode, "coercionMode");
        if (maximumNestingDepth < 1) {
            throw new IllegalArgumentException("maximumNestingDepth must be positive");
        }
    }

    /**
     * Require a single JSON value with standard syntax and disable implicit coercions.
     *
     * @param maximumNestingDepth Maximum nesting depth, at least one
     * @return The strict read options
     * @since 5.3.3
     */
    public static JsonReadOptions strict(int maximumNestingDepth) {
        return new JsonReadOptions(maximumNestingDepth, CoercionMode.STRICT, true, true);
    }

    /**
     * Default conversions performed when binding a JSON value to a Java type.
     * Explicit property settings and custom deserializers still control their own conversions.
     *
     * @since 5.3.3
     */
    @Experimental
    public enum CoercionMode {
        /** Keep the mapper's configured conversions. */
        DEFAULT,
        /**
         * Disable implicit conversions between strings, numbers and booleans, floating-point
         * to integer conversion and single-value array wrapping and unwrapping.
         */
        STRICT
    }
}
