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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A Java bean with blocking methods, for a TypeScript class to be given.
 */
public class RateStore {

    private final List<String> threads = new CopyOnWriteArrayList<>();
    private final List<String> recorded = new CopyOnWriteArrayList<>();

    @Blocking
    public double findRate(String sku) {
        threads.add(Thread.currentThread().isVirtual() ? "virtual" : Thread.currentThread().getName());
        return sku.length() * 1.5;
    }

    @Blocking
    public void record(String sku, int count) {
        threads.add(Thread.currentThread().isVirtual() ? "virtual" : Thread.currentThread().getName());
        recorded.add(sku + " x" + count);
    }

    public String name() {
        return "rates";
    }

    public List<String> threads() {
        return new ArrayList<>(threads);
    }

    public List<String> recorded() {
        return new ArrayList<>(recorded);
    }
}
