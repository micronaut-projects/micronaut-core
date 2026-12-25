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
package io.micronaut.typescript.typings.farther;

import java.util.List;

/**
 * A type whose method has a type parameter of its own.
 */
public class Pad {

    /**
     * @param <T> The type of the page
     * @return The page
     */
    public <T> T page() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param <L> The type of a line
     * @return The lines
     */
    public <L> List<L> lines() {
        throw new UnsupportedOperationException();
    }
}
