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

import org.jspecify.annotations.Nullable;

import java.util.function.Supplier;

/**
 * A Java bean that throws what it is handed, for a TypeScript class to catch.
 */
public class Thrower {

    private @Nullable RuntimeException next;

    /**
     * @param failure What the next call of {@link #raiseNext()} throws
     */
    public void setNext(RuntimeException failure) {
        this.next = failure;
    }

    /**
     * @param failure An exception
     * @return Nothing: it throws the exception, or one that names the class of what it was handed
     */
    public String raise(Object failure) {
        if (failure instanceof RuntimeException exception) {
            throw exception;
        }
        throw new IllegalArgumentException(failure.getClass().getName());
    }

    /**
     * @return Nothing: it throws the exception it was set to throw
     */
    public String raiseNext() {
        RuntimeException failure = next;
        if (failure == null) {
            throw new IllegalStateException("nothing to throw");
        }
        throw failure;
    }

    /**
     * @param call A call
     * @return What the call returns
     */
    public String attempt(Supplier<String> call) {
        return call.get();
    }
}
