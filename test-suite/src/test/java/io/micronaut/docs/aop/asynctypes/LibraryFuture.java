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
package io.micronaut.docs.aop.asynctypes;

import java.util.concurrent.CompletionStage;

/**
 * The asynchronous type of a library that does not implement {@link CompletionStage}.
 *
 * @param <T> The type of the value
 */
public final class LibraryFuture<T> {
    private final CompletionStage<T> stage;

    private LibraryFuture(CompletionStage<T> stage) {
        this.stage = stage;
    }

    public static <T> LibraryFuture<T> fromStage(CompletionStage<T> stage) {
        return new LibraryFuture<>(stage);
    }

    public CompletionStage<T> toStage() {
        return stage;
    }
}
