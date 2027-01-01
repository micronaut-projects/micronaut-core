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

/**
 * A Java interface with a default method and a nested type of its own named {@code Required}, the name the
 * declarations give the type a class implements in place of an interface with default methods.
 */
public interface Tagged {

    String tag();

    default String label() {
        return "[" + tag() + "]";
    }

    /**
     * A nested interface that only shares the name, without default methods, which a class implements as it is.
     */
    interface Required {

        String need();
    }
}
