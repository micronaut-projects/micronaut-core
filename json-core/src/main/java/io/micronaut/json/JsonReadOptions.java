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
 * Immutable. Start from {@link #DEFAULT}, which keeps every mapper setting, or from
 * {@link #strict(int)}, and change single options with the {@code with} methods. An option
 * that is not enabled leaves the corresponding mapper setting in effect: options only ever add
 * restrictions.
 *
 * <p>Experimental: this API may change in a future minor release.
 *
 * @since 5.3.3
 */
@Experimental
public final class JsonReadOptions {
    /**
     * Options that add no restriction: the mapper keeps its own settings.
     */
    public static final JsonReadOptions DEFAULT = new JsonReadOptions(Integer.MAX_VALUE, CoercionMode.DEFAULT, false, false);

    private final int maximumNestingDepth;
    private final CoercionMode coercionMode;
    private final boolean strictSyntax;
    private final boolean failOnTrailingTokens;

    private JsonReadOptions(int maximumNestingDepth,
                            CoercionMode coercionMode,
                            boolean strictSyntax,
                            boolean failOnTrailingTokens) {
        this.maximumNestingDepth = maximumNestingDepth;
        this.coercionMode = coercionMode;
        this.strictSyntax = strictSyntax;
        this.failOnTrailingTokens = failOnTrailingTokens;
    }

    /**
     * Require a single JSON value with standard syntax and disable implicit coercions: the same
     * as {@link #DEFAULT} with the given nesting depth, {@link CoercionMode#STRICT}, strict
     * syntax and trailing token checks enabled.
     *
     * @param maximumNestingDepth Maximum nesting depth, at least one
     * @return The strict read options
     * @throws IllegalArgumentException If the maximum nesting depth is less than one
     */
    public static JsonReadOptions strict(int maximumNestingDepth) {
        return DEFAULT.withMaximumNestingDepth(maximumNestingDepth)
            .withCoercionMode(CoercionMode.STRICT)
            .withStrictSyntax(true)
            .withFailOnTrailingTokens(true);
    }

    /**
     * Returns the maximum number of open objects and arrays during parsing.
     *
     * @return The maximum nesting depth, counting the root container as one, or
     * {@link Integer#MAX_VALUE} to keep the mapper's limit
     */
    public int maximumNestingDepth() {
        return maximumNestingDepth;
    }

    /**
     * Limit the number of open objects and arrays during parsing, counting the root container as
     * one. A lower limit of the mapper still applies.
     *
     * @param maximumNestingDepth The maximum nesting depth, at least one
     * @return A copy of these options with the given maximum nesting depth
     * @throws IllegalArgumentException If the maximum nesting depth is less than one
     */
    public JsonReadOptions withMaximumNestingDepth(int maximumNestingDepth) {
        if (maximumNestingDepth < 1) {
            throw new IllegalArgumentException("maximumNestingDepth must be at least 1, was " + maximumNestingDepth);
        }
        return new JsonReadOptions(maximumNestingDepth, coercionMode, strictSyntax, failOnTrailingTokens);
    }

    /**
     * Returns how to handle values whose JSON type differs from the target type.
     *
     * @return The coercion mode
     */
    public CoercionMode coercionMode() {
        return coercionMode;
    }

    /**
     * Select how to handle values whose JSON type differs from the target type.
     *
     * @param coercionMode The coercion mode
     * @return A copy of these options with the given coercion mode
     */
    public JsonReadOptions withCoercionMode(CoercionMode coercionMode) {
        Objects.requireNonNull(coercionMode, "coercionMode");
        return new JsonReadOptions(maximumNestingDepth, coercionMode, strictSyntax, failOnTrailingTokens);
    }

    /**
     * Returns whether JSON syntax extensions such as comments and trailing commas are disabled.
     *
     * @return Whether only standard JSON syntax is accepted
     */
    public boolean strictSyntax() {
        return strictSyntax;
    }

    /**
     * Select whether to disable JSON syntax extensions such as comments and trailing commas.
     *
     * <p>{@code false} keeps the mapper's setting; it never enables syntax extensions.
     *
     * @param strictSyntax Whether to accept only standard JSON syntax
     * @return A copy of these options with the given syntax setting
     */
    public JsonReadOptions withStrictSyntax(boolean strictSyntax) {
        return new JsonReadOptions(maximumNestingDepth, coercionMode, strictSyntax, failOnTrailingTokens);
    }

    /**
     * Returns whether additional input after the first value is rejected.
     *
     * @return Whether trailing tokens are rejected
     */
    public boolean failOnTrailingTokens() {
        return failOnTrailingTokens;
    }

    /**
     * Select whether to reject additional input after the first value, except whitespace and
     * any comments allowed by the parser.
     *
     * <p>{@code false} keeps the mapper's setting; it never allows trailing tokens the mapper
     * rejects.
     *
     * @param failOnTrailingTokens Whether to reject trailing tokens
     * @return A copy of these options with the given trailing token setting
     */
    public JsonReadOptions withFailOnTrailingTokens(boolean failOnTrailingTokens) {
        return new JsonReadOptions(maximumNestingDepth, coercionMode, strictSyntax, failOnTrailingTokens);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof JsonReadOptions other
            && maximumNestingDepth == other.maximumNestingDepth
            && coercionMode == other.coercionMode
            && strictSyntax == other.strictSyntax
            && failOnTrailingTokens == other.failOnTrailingTokens;
    }

    @Override
    public int hashCode() {
        return Objects.hash(maximumNestingDepth, coercionMode, strictSyntax, failOnTrailingTokens);
    }

    @Override
    public String toString() {
        return "JsonReadOptions{maximumNestingDepth=" + maximumNestingDepth
            + ", coercionMode=" + coercionMode
            + ", strictSyntax=" + strictSyntax
            + ", failOnTrailingTokens=" + failOnTrailingTokens + '}';
    }

    /**
     * How the mapper treats a JSON value whose type differs from the target Java type.
     * Explicit property settings and custom deserializers still control their own conversions.
     *
     * <p>Experimental: this API may change in a future minor release.
     *
     * @since 5.3.3
     */
    @Experimental
    public enum CoercionMode {
        /** Keep the mapper's configured conversions. */
        DEFAULT,
        /**
         * Disable implicit conversions: between strings, numbers and booleans, including types
         * read from text such as URIs, locales and paths; from floating-point numbers to
         * integers; from numeric indexes to enums, including map keys; from empty and blank
         * strings and empty arrays to null objects; from strings to floating-point arrays, unless
         * the implementation's binary format is requested; and single-value array wrapping and
         * unwrapping. Integers still convert to floating-point types, and date and time types
         * keep their numeric timestamp formats.
         */
        STRICT
    }
}
