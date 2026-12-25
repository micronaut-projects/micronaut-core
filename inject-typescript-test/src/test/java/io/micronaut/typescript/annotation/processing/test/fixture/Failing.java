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
import java.util.concurrent.CompletionStage;

/**
 * A Java bean whose methods fail, for a TypeScript class to call.
 */
public class Failing {

    public String fail(String message) {
        throw new IllegalStateException(message);
    }

    public String failChecked(String message) throws java.io.IOException {
        throw new java.io.IOException(message);
    }

    public CompletionStage<String> failLater(String message) {
        return CompletableFuture.failedFuture(new IllegalStateException(message));
    }
}
