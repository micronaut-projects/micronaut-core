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

import io.micronaut.core.annotation.Blocking;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A functional interface that is put together from others by its own methods, as a specification of a query is.
 *
 * @param <T> What it is asked of
 */
public interface Rule<T extends CharSequence> {

    @Nullable Boolean matches(T value, int least);

    /**
     * @param rule A rule
     * @param <T> What it is asked of
     * @return The rule it was given
     */
    static <T extends CharSequence> Rule<T> where(Rule<T> rule) {
        return rule;
    }

    /**
     * @param other Another rule
     * @return A rule that matches what either does
     */
    default Rule<T> or(Rule<T> other) {
        return (value, least) -> Boolean.TRUE.equals(matches(value, least)) || Boolean.TRUE.equals(other.matches(value, least));
    }

    /**
     * Another functional interface, of the same number of parameters.
     */
    interface Order {
        int place(String value, int least);
    }

    /**
     * One that overrides the method of the interface it extends, by its own type variable: its raw type has two.
     *
     * @param <T> The type of a value
     * @param <R> The type of a result
     */
    interface Callback<T, R> extends Function<List<T>, R> {
        @Override
        default R apply(List<T> values) {
            return call(values);
        }

        R call(List<T> values);
    }

    /**
     * One whose type parameter has itself in its bound.
     *
     * @param <T> The type of a value
     */
    interface Largest<T extends Comparable<T>> {
        T of(List<T> values);
    }

    /**
     * The two together, which Java has no lambda of without its type arguments.
     *
     * @param <T> The type of a value
     */
    interface Unmade<T extends Comparable<T>> extends Function<List<T>, T> {
        @Override
        default T apply(List<T> values) {
            return first(values);
        }

        T first(List<T> values);
    }

    /**
     * One that says what the interface it extends returns.
     *
     * @param <T> Nothing the method has
     */
    interface Size<T> extends Supplier<Long> {
    }

    /**
     * What takes either.
     */
    class Book {

        @Blocking
        public String ask(Rule<String> rule) {
            return "rule " + rule.matches("abc", 3);
        }

        @Blocking
        public String ask(Order order) {
            return "order " + order.place("abc", 3);
        }

        public String call(Callback<String, String> callback) {
            return callback.apply(List.of("a", "b"));
        }

        public String largest(Largest<String> largest) {
            return largest.of(List.of("a", "c", "b"));
        }

        public String unmade(Unmade<String> unmade) {
            return unmade.first(List.of("a", "b"));
        }

        public long size(Size<String> size) {
            return size.get();
        }

        public String tell(Rule<String> rule) {
            return "rule " + rule.matches("abc", 3);
        }

        public String tell(Order order) {
            return "order " + order.place("abc", 3);
        }
    }
}
