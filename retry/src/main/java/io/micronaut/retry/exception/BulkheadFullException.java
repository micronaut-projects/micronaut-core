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
package io.micronaut.retry.exception;

import io.micronaut.core.annotation.Experimental;

/**
 * Thrown when a call finds no place in a bulkhead, see {@link io.micronaut.retry.annotation.Bulkhead}.
 * Like a {@link CircuitOpenException} it says that the advice refused the call, not that the method failed.
 *
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Experimental
public class BulkheadFullException extends RetryException {

    /**
     * @param message The message
     */
    public BulkheadFullException(String message) {
        super(message);
    }
}
