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
package io.micronaut.typescript.typings.farther;

/**
 * A type that only a type of a package that is not selected extends.
 *
 * @param <S> The type of the shape
 */
public abstract class Shape<S extends Shape<S>> implements Scalable<S> {

    /**
     * @return A type that only this one names
     */
    public Unit unit() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param name The name of the unit
     * @param <U> The type of the unit
     * @return A unit
     */
    public <U> U unit(String name) {
        throw new UnsupportedOperationException();
    }

    /**
     * @param value A value
     * @param <V> A type that what is returned does not name
     * @return A title
     */
    public <V> Object title(String value) {
        throw new UnsupportedOperationException();
    }

    /**
     * @param <T> The type of the copy
     * @return A copy
     */
    public <T extends Shape<T>> T copy() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param <C> The type of the corner
     * @return A corner
     */
    public <C extends Corner> C corner() {
        throw new UnsupportedOperationException();
    }

    /**
     * A type nested in it.
     */
    public static class Corner {
    }
}
