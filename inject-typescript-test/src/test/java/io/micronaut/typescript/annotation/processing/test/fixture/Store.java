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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * A Java bean that keeps objects of a type it only knows as a type variable, as a repository does, for a TypeScript
 * class to keep its data in.
 *
 * @param <T> The type of the objects
 */
public class Store<T> {

    private final List<T> items = new ArrayList<>();

    public synchronized T save(T item) {
        items.add(item);
        return item;
    }

    public synchronized T first() {
        return items.get(0);
    }

    public synchronized List<T> all() {
        return new ArrayList<>(items);
    }

    public synchronized Map<String, T> numbered() {
        Map<String, T> numbered = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            numbered.put(String.valueOf(i), items.get(i));
        }
        return numbered;
    }

    public synchronized Optional<T> find(int index) {
        return index < items.size() ? Optional.of(items.get(index)) : Optional.empty();
    }

    public CompletionStage<T> later(int index) {
        return CompletableFuture.supplyAsync(() -> all().get(index));
    }

    @Blocking
    public T load(int index) {
        return all().get(index);
    }

    public synchronized Slice<T> slice() {
        return new Slice<>(items, 0);
    }

    public synchronized int size() {
        return items.size();
    }
}
