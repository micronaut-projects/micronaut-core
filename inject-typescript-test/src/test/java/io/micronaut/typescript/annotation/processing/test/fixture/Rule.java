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

        public String tell(Rule<String> rule) {
            return "rule " + rule.matches("abc", 3);
        }

        public String tell(Order order) {
            return "order " + order.place("abc", 3);
        }
    }
}
