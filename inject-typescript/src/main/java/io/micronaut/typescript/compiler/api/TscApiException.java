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
package io.micronaut.typescript.compiler.api;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

/**
 * A request the TypeScript compiler rejected, or a failure to talk to its process.
 */
@Experimental
@Internal
public final class TscApiException extends RuntimeException {

    private final @Nullable String method;
    private final boolean connectionLost;

    /**
     * @param method The API method, if the failure belongs to one request
     * @param message The message
     * @param cause The cause
     */
    public TscApiException(@Nullable String method, String message, @Nullable Throwable cause) {
        this(method, message, cause, false);
    }

    /**
     * @param method The API method, if the failure belongs to one request
     * @param message The message
     * @param cause The cause
     * @param connectionLost Whether the process of the compiler could not be talked to, as when it died
     */
    public TscApiException(@Nullable String method, String message, @Nullable Throwable cause, boolean connectionLost) {
        super(method == null ? message : method + ": " + message, cause);
        this.method = method;
        this.connectionLost = connectionLost;
    }

    /**
     * @return Whether the process of the compiler could not be talked to, as when it died in a request: a new process
     *     may serve the request, where a request the compiler rejected would be rejected again
     */
    public boolean isConnectionLost() {
        return connectionLost;
    }

    /**
     * @return The API method the failure belongs to
     */
    public @Nullable String getMethod() {
        return method;
    }
}
