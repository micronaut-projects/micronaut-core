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
package io.micronaut.typescript.annotation.processing.test.fixture;

import java.util.function.Function;

/**
 * A Java interface whose methods return functional interfaces, as a request binder returns a binding result (BL127).
 */
public interface Parsing {

    /**
     * @return What reads a number of a text
     */
    Function<String, Integer> parser();

    /**
     * @param minimum The fewest characters a text has
     * @return What accepts a text of that many characters or more
     */
    Check check(int minimum);

    /**
     * Accepts a text or not.
     */
    @FunctionalInterface
    interface Check {

        /**
         * @param value A text
         * @return Whether it is accepted
         */
        boolean accepts(String value);
    }
}
