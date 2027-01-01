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

/**
 * A Java object with a name that has a method that blocks and others that do not.
 */
public class Desk {

    @Blocking
    public String find(String key) {
        return key + (Thread.currentThread().isVirtual() ? " elsewhere" : " here");
    }

    public String find(One matcher) {
        return "one " + matcher.apply("a");
    }

    public String find(Two matcher) {
        return "two " + matcher.apply("a", "b");
    }

    /**
     * Takes one parameter.
     */
    @FunctionalInterface
    public interface One {
        String apply(String key);
    }

    /**
     * Takes two parameters.
     */
    @FunctionalInterface
    public interface Two {
        String apply(String key, String other);
    }
}
