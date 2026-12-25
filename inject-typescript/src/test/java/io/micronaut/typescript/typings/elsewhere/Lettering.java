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

import io.micronaut.typescript.typings.farther.Scalable;

/**
 * A class that is not public, with one nested in it that says it is.
 */
abstract class Lettering {

    /**
     * What a public class of the package extends.
     *
     * @param <B> The type of the builder
     */
    public abstract static class Builder<B> extends Painted<B> {

        /**
         * @param text The text
         * @return The builder
         */
        public B lettered(String text) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * What that one extends in turn.
     *
     * @param <P> The type of the builder
     */
    abstract static class Painted<P> implements Scalable<P> {

        /**
         * @param color The color
         * @return The builder
         */
        public P painted(String color) {
            throw new UnsupportedOperationException();
        }

        /**
         * @return What reflection cannot call, as it is final and has no bridge
         */
        public final String primer() {
            return "primer";
        }
    }
}
