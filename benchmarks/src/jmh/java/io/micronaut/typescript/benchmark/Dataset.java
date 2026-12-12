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
package io.micronaut.typescript.benchmark;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * The dataset of HttpArena's JSON profile, read once from the copy beside this class.
 */
@Requires(property = "spec.name", value = JsonRouteBenchmark.SPEC_NAME)
@Singleton
public final class Dataset {

    private final List<Item> items;

    Dataset(JsonMapper jsonMapper) {
        try (InputStream in = Dataset.class.getResourceAsStream("dataset.json")) {
            if (in == null) {
                throw new IllegalStateException("No dataset.json beside " + Dataset.class.getName());
            }
            List<Item> read = jsonMapper.readValue(in.readAllBytes(), Argument.listOf(Item.class));
            if (read == null) {
                throw new IllegalStateException("The dataset is null, not a list of items");
            }
            this.items = List.copyOf(read);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * @return The items
     */
    public List<Item> items() {
        return items;
    }
}
