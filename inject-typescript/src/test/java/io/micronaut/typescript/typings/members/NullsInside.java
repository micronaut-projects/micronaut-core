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

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * Types that have null inside: a type argument, the bound of a wildcard and what an array holds.
 *
 * @param <T> A type
 */
public abstract class NullsInside<T> {

    public @Nullable String @Nullable [] field = null;

    public abstract CompletionStage<@Nullable String> later(String id);

    public abstract CompletionStage<@Nullable T> laterOf();

    public abstract @Nullable List<String> list();

    public abstract Map<String, List<@Nullable String>> deep();

    public abstract List<? extends @Nullable String> bound();

    public abstract String @Nullable [] array();

    public abstract @Nullable String[] elements();

    public abstract Inner<@Nullable String> inner();

    public abstract NullsInside<@Nullable String>.Inner<Integer> innerOfOne();

    public abstract List<NullsInside<String>.@Nullable Inner<String>> inners();

    public abstract void named(Map<@Nullable String, Integer> byName);

    public abstract void take(Set<@Nullable String> set, List<List<@Nullable String>> lists);

    public abstract void apply(Function<String, @Nullable String> function);

    public abstract void all(@Nullable String... values);

    public abstract <N extends @Nullable NullsInside<@Nullable String>> Bounded<@Nullable Named, Named> bounded(N value);

    /**
     * A type that bounds type parameters.
     */
    public interface Named {
        String name();
    }

    /**
     * A class with one type parameter whose bound may be null, and one whose bound may not.
     *
     * @param <A> A type that may be null
     * @param <B> A type that may not
     */
    public abstract static class Bounded<A extends @Nullable Named, B extends Named> {
    }

    /**
     * An inner class, whose type arguments are reached through this one.
     *
     * @param <E> A type
     */
    public class Inner<E> {
        public E value() {
            throw new UnsupportedOperationException();
        }
    }
}
