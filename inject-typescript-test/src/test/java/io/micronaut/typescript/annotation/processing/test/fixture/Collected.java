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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Takes the collections of Java, as a library does, and tells what it was given.
 */
public final class Collected {

    private Collected() {
    }

    /**
     * @param values A list
     * @return Its elements, with the class of the list, which is a copy where JavaScript handed an array
     */
    public static String list(List<String> values) {
        return String.join(",", values) + " " + values.getClass().getSimpleName();
    }

    /**
     * @param values A collection
     * @return Its elements
     */
    public static String collection(Collection<String> values) {
        return String.join(",", values);
    }

    /**
     * @param values An iterable
     * @return Its elements
     */
    public static String iterable(Iterable<String> values) {
        List<String> all = new ArrayList<>();
        values.forEach(all::add);
        return String.join(",", all);
    }

    /**
     * @param values A set
     * @return Its elements, in order
     */
    public static String set(Set<String> values) {
        return String.join(",", new java.util.TreeSet<>(values));
    }

    /**
     * @param values A map
     * @return Its entries, ordered by key
     */
    public static String map(Map<String, Integer> values) {
        return new TreeMap<>(values).toString();
    }
}
