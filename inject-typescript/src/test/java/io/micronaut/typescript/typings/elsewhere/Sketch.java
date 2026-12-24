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
package io.micronaut.typescript.typings.elsewhere;

import io.micronaut.typescript.typings.farther.Pad;

import java.util.List;

/**
 * A type whose type parameter has the name of the one of the method it overrides.
 *
 * @param <T> The type of what is on its page
 */
public class Sketch<T> extends Pad {

    @Override
    @SuppressWarnings("unchecked")
    public List<T> page() {
        return List.of();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<String> lines() {
        return List.of();
    }
}
