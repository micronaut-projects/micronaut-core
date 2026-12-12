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

import java.util.List;
import java.util.Optional;

/**
 * A Java object that a method of a Java bean returns, and that holds objects of a type it only knows as a type
 * variable, as a page of a repository does.
 *
 * @param <T> The type of the objects
 */
public final class Slice<T> {

    private final List<T> content;
    private final int number;

    /**
     * @param content The objects
     * @param number The number of the slice
     */
    public Slice(List<T> content, int number) {
        this.content = List.copyOf(content);
        this.number = number;
    }

    /**
     * @return The objects
     */
    public List<T> getContent() {
        return content;
    }

    /**
     * @return The first object
     */
    public T first() {
        return content.get(0);
    }

    /**
     * @return The last object, if there is one
     */
    public Optional<T> last() {
        return content.isEmpty() ? Optional.empty() : Optional.of(content.get(content.size() - 1));
    }

    /**
     * @return The number of the slice
     */
    public int getNumber() {
        return number;
    }

    /**
     * @return The slice after this one, which holds the same objects
     */
    public Slice<T> next() {
        return new Slice<>(content, number + 1);
    }

    /**
     * @param item An object
     * @return The Java class the object arrived as, and whether the slice holds an object equal to it
     */
    public String describe(T item) {
        return item.getClass().getName() + " " + content.stream().anyMatch(held -> held.toString().equals(item.toString()));
    }
}
