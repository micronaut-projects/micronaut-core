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
package io.micronaut.inject.factory.parameterizedfactory;

import io.micronaut.context.annotation.Parameter;
import io.micronaut.context.annotation.Prototype;

import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.SequencedSet;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;

public final class CollectionParamBeans {
    private CollectionParamBeans() {
    }

    @Prototype
    public record SetParam(@Parameter Set<Integer> value) {
    }

    @Prototype
    public record SequencedSetParam(@Parameter SequencedSet<Integer> value) {
    }

    @Prototype
    public record SortedSetParam(@Parameter SortedSet<Integer> value) {
    }

    @Prototype
    public record DequeParam(@Parameter Deque<Integer> value) {
    }

    @Prototype
    public record ListParam(@Parameter List<Integer> value) {
    }

    @Prototype
    public record NestedListParam(@Parameter List<Set<Integer>> value) {
    }

    @Prototype
    public record MapParam(@Parameter Map<String, Integer> value) {
    }

    @Prototype
    public record SortedMapParam(@Parameter SortedMap<String, Integer> value) {
    }

    @Prototype
    public record RawMapParam(@Parameter Map value) {
    }

    @Prototype
    public record ObjectMapParam(@Parameter Map<String, Object> value) {
    }

    @Prototype
    public record ObjectListParam(@Parameter List<Object> value) {
    }

    @Prototype
    public record PropertiesParam(@Parameter Properties value) {
    }

    @Prototype
    public record IntKeyMapParam(@Parameter IntKeyMap value) {
    }

    @Prototype
    public record CustomIterableParam(@Parameter CustomIterable<Integer> value) {
    }

    @Prototype
    public record IterableParam(@Parameter Iterable<Integer> value) {
    }

    public static final class IntKeyMap extends HashMap<Integer, String> {
    }

    public record CustomIterable<T>(List<T> elements) implements Iterable<T> {
        @Override
        public Iterator<T> iterator() {
            return elements.iterator();
        }
    }
}
