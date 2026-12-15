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
package io.micronaut.python.compiler;

/**
 * Interface combining concrete, wildcard, and method-type-variable {@link Class} parameters
 * for testing bridge parameter type generation.
 */
public interface GenericClassParamBridge {

    /**
     * Concrete and wildcard {@code Class} parameters alongside a method type variable.
     *
     * @param tag The string class tag
     * @param anyType A wildcard class
     * @param item A generic item
     * @param <M> The item type
     * @return The inspection summary
     */
    <M> String inspect(Class<String> tag, Class<?> anyType, M item);

    /**
     * Method whose single type variable is carried directly by {@code Class<T>}.
     *
     * @param type The requested type
     * @param <T> The return type
     * @return The read value
     */
    <T> T read(Class<T> type);
}
