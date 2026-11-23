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
package io.micronaut.typescript.typings.elsewhere;

/**
 * A type of a package that is not selected, which a selected one names.
 */
public class Outline {

    /**
     * @return A type that only this one names
     */
    public NamedInTurn next() {
        throw new UnsupportedOperationException();
    }

    /**
     * A type nested in it.
     */
    public static class Part {

        /**
         * @return Its title
         */
        public String title() {
            return "title";
        }
    }
}
