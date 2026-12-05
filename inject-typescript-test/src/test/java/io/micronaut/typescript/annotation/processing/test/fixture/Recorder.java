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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A Java bean that keeps what a TypeScript class tells it, with the thread it was told on, and counts for it: state
 * that every event loop and the specification see alike.
 */
public class Recorder {

    private final List<String> recorded = new CopyOnWriteArrayList<>();
    private final AtomicInteger count = new AtomicInteger();

    public void record(String what) {
        recorded.add(what + " on " + Thread.currentThread().getName());
    }

    public int next() {
        return count.incrementAndGet();
    }

    public List<String> recorded() {
        return new ArrayList<>(recorded);
    }
}
