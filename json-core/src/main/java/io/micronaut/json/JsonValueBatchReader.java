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
package io.micronaut.json;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;

/**
 * Lazy reader over a contiguous batch of complete JSON values backed by a byte array, allowing a
 * {@link JsonMapper} to read the values of a chunk with one parser. Each value decodes as it
 * would on its own, e.g. without object ids shared between values.
 *
 * @param <T> The element type
 * @since 5.3.0
 */
@Experimental
public interface JsonValueBatchReader<T> extends Closeable {

    /**
     * Check whether another value is available in the batch.
     *
     * @return {@code true} if another value is available
     * @throws IOException If advancing the parser fails
     */
    boolean hasNext() throws IOException;

    /**
     * Read and return the next value in the batch, or {@code null} if the JSON value is {@code null}.
     *
     * @return The decoded value, or {@code null}
     * @throws IOException If decoding fails
     */
    @Nullable
    T next() throws IOException;

    /**
     * Skip the next value in the batch without binding it: its JSON is read, and fails as it does
     * when the value is read, e.g. on a limit of the parser. A reader that cannot skip a value
     * reads it.
     *
     * @throws IOException If the JSON of the value is malformed
     * @since 5.3.0
     */
    default void skip() throws IOException {
        next();
    }

    @Override
    void close();
}
