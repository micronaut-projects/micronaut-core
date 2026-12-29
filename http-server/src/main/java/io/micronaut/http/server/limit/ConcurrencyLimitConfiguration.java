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

import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.http.server.HttpServerConfiguration;
import org.jspecify.annotations.Nullable;

import java.time.Duration;

/**
 * The configuration of a limit of {@link ConcurrencyLimit}, under
 * {@code micronaut.server.concurrency-limits.<name>}. The limit named
 * {@value ConcurrencyLimit#GLOBAL} applies to every request.
 *
 * @since 5.4.0
 */
@EachProperty(ConcurrencyLimitConfiguration.PREFIX)
@Experimental
public class ConcurrencyLimitConfiguration {

    /**
     * The prefix of the limits.
     */
    public static final String PREFIX = HttpServerConfiguration.PREFIX + ".concurrency-limits";

    /**
     * The default value of the {@code Retry-After} header of a rejected request.
     */
    public static final Duration DEFAULT_RETRY_AFTER = Duration.ofSeconds(1);

    private final String name;
    private int maxConcurrent;
    private Duration maxWaitTime = Duration.ZERO;
    private @Nullable Duration retryAfter = DEFAULT_RETRY_AFTER;
    private Position position = Position.BEFORE_SECURITY;

    /**
     * @param name The name of the limit
     */
    public ConcurrencyLimitConfiguration(@Parameter String name) {
        this.name = name;
    }

    /**
     * @return The name of the limit
     */
    public String getName() {
        return name;
    }

    /**
     * @return The maximum number of requests in flight at the same time, per request key
     */
    public int getMaxConcurrent() {
        return maxConcurrent;
    }

    /**
     * The maximum number of requests that may be in flight at the same time for one request key,
     * see {@link ConcurrencyLimitKeyResolver}. Required, must be positive.
     *
     * @param maxConcurrent The maximum number of requests in flight
     */
    public void setMaxConcurrent(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent;
    }

    /**
     * @return The maximum time a request waits for a free permit
     */
    public Duration getMaxWaitTime() {
        return maxWaitTime;
    }

    /**
     * The maximum time a request waits for a free permit before it is rejected. Default
     * {@code 0s}: a request is rejected right away when the limit is full. Waiting requests are
     * held in memory, so keep this short.
     *
     * @param maxWaitTime The maximum wait time
     */
    public void setMaxWaitTime(@Nullable Duration maxWaitTime) {
        this.maxWaitTime = maxWaitTime == null ? Duration.ZERO : maxWaitTime;
    }

    /**
     * @return The value of the {@code Retry-After} header of a rejected request, or {@code null}
     */
    public @Nullable Duration getRetryAfter() {
        return retryAfter;
    }

    /**
     * The value of the {@code Retry-After} header of a rejected request, rounded up to whole
     * seconds. Default {@code 1s}. {@code 0s} omits the header. Must not be negative.
     *
     * @param retryAfter The value of the {@code Retry-After} header
     */
    public void setRetryAfter(@Nullable Duration retryAfter) {
        this.retryAfter = retryAfter == null || retryAfter.isZero() ? null : retryAfter;
    }

    /**
     * @return Where the limit runs among the filters
     */
    public Position getPosition() {
        return position;
    }

    /**
     * Where the limit of the routes runs among the filters. Default
     * {@link Position#BEFORE_SECURITY before-security}: a rejected request costs no
     * authentication, but unauthenticated requests take permits, and a
     * {@link ConcurrencyLimitKeyResolver} cannot see the authenticated user.
     * {@link Position#AFTER_SECURITY after-security} runs the limit once the request is
     * authenticated. The global limit always runs before the route is matched, so before security.
     *
     * @param position The position of the limit
     */
    public void setPosition(@Nullable Position position) {
        this.position = position == null ? Position.BEFORE_SECURITY : position;
    }

    /**
     * Where a limit runs among the filters.
     */
    public enum Position {
        /**
         * After the metrics and tracing filters, before the session and security filters.
         */
        BEFORE_SECURITY,
        /**
         * After the security filters: only authenticated requests take permits.
         */
        AFTER_SECURITY
    }
}
