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
 * A Java object whose method declares no type for what it is given, as a generic method does once it is compiled.
 */
public final class Untyped {

    /**
     * @param value Anything
     * @return The name of the Java class it arrived as
     */
    public String typeOf(Object value) {
        return value.getClass().getName();
    }

    /**
     * @param value Anything
     * @return The name of the Java class it arrived as, and what it holds
     */
    public String describe(Object value) {
        return value.getClass().getName() + " " + value;
    }
}
