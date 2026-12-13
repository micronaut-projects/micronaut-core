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
package io.micronaut.http.server.limit;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.http.server.exceptions.HttpServerException;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

/**
 * Thrown for a request that is rejected because a limit of {@link ConcurrencyLimit} is full.
 * {@link ConcurrencyLimitExceededHandler} answers it with {@code 503 Service Unavailable}.
 *
 * @since 5.4.0
 */
@Experimental
public final class ConcurrencyLimitExceededException extends HttpServerException {

    private final transient ConcurrencyLimiter limiter;
    private final @Nullable Duration retryAfter;

    /**
     * @param limiter The limiter that rejected the request
     * @param retryAfter The value of the {@code Retry-After} header, or {@code null}
     */
    public ConcurrencyLimitExceededException(ConcurrencyLimiter limiter, @Nullable Duration retryAfter) {
        super("Concurrency limit " + limiter.getName() + " exceeded");
        this.limiter = limiter;
        this.retryAfter = retryAfter;
    }

    /**
     * @return The limiter that rejected the request
     */
    public ConcurrencyLimiter getLimiter() {
        return limiter;
    }

    /**
     * @return The value of the {@code Retry-After} header, or {@code null} to omit it
     */
    public @Nullable Duration getRetryAfter() {
        return retryAfter;
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        // thrown for every rejected request under load, where the stack trace tells nothing
        return this;
    }
}
