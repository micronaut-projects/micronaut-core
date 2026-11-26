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

/**
 * What a repository is to a class of TypeScript that leaves its methods to the framework: an interface of Java
 * whose methods block, with a type variable for what it keeps.
 *
 * @param <T> The type of what is kept
 */
@Blocking
public interface Ledger<T> {

    /**
     * @param item An item
     * @return The item, kept
     */
    T keep(T item);

    /**
     * @return How the thread is named that the method ran on, {@code virtual} for a virtual thread
     */
    String thread();

    /**
     * @param reason Why
     * @return Nothing: the method fails with the reason
     */
    String refuse(String reason);
}
