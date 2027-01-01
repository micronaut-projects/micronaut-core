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

import java.util.Optional;

/**
 * A Java object that reaches TypeScript from outside and holds an object of a type it only knows as a type variable,
 * as the response of an HTTP client holds its body.
 *
 * @param <T> The type of the object
 */
public final class Envelope<T> {

    private final T body;

    /**
     * @param body The object
     */
    public Envelope(T body) {
        this.body = body;
    }

    /**
     * @return The object
     */
    public T body() {
        return body;
    }

    /**
     * @return The object, if there is one
     */
    public Optional<T> getBody() {
        return Optional.ofNullable(body);
    }
}
