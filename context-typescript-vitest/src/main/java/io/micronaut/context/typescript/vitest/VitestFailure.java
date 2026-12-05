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
package io.micronaut.context.typescript.vitest;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

/**
 * A test failed with an error that is no failed assertion: something it called threw, or it did not end in time.
 *
 * @since 5.4.0
 */
@Experimental
public final class VitestFailure extends RuntimeException {

    private final String name;

    /**
     * @param name The name of the error of JavaScript, such as {@code TypeError}
     * @param message Its message
     */
    public VitestFailure(String name, String message) {
        this(name, message, null);
    }

    /**
     * @param name The name of the error of JavaScript, such as {@code TypeError}
     * @param message Its message
     * @param cause The Java exception thrown in the test, with its own frames and causes, or {@code null}
     */
    public VitestFailure(String name, String message, @Nullable Throwable cause) {
        super(message.isEmpty() ? name : name + ": " + message, cause);
        this.name = name;
    }

    /**
     * @return The name of the error of JavaScript
     */
    public String getName() {
        return name;
    }
}
