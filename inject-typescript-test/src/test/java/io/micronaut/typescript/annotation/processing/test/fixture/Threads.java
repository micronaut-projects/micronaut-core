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

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * A Java bean that tells a TypeScript class which thread it is running on.
 */
public class Threads {

    public String current() {
        return Thread.currentThread().getName();
    }

    /**
     * Calls a function on a thread that is no event loop, as a library does that takes a callback.
     *
     * @param function The function
     * @param value What it is called with
     * @return What it returned, and whether the thread that called it was an event loop
     */
    public CompletableFuture<String> elsewhere(Function<String, String> function, String value) {
        return CompletableFuture.supplyAsync(() -> function.apply(value) + " called on " + (Thread.currentThread().getName().contains("loop") ? "a loop" : "another thread"));
    }
}
