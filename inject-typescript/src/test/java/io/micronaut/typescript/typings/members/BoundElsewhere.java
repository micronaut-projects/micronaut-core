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
package io.micronaut.typescript.typings.members;

/**
 * A type variable bound by a type that is imported by another name.
 *
 * @param <T> The type of its part
 */
public class BoundElsewhere<T extends io.micronaut.typescript.typings.elsewhere.Outline> {

    /**
     * @return Its part
     */
    public T part() {
        return null;
    }

    /**
     * @return The type of its own package
     */
    public Outline own() {
        return null;
    }

    /**
     * @return The type of the other package, which declares it
     */
    public io.micronaut.typescript.typings.elsewhere.Outline other() {
        return null;
    }
}
