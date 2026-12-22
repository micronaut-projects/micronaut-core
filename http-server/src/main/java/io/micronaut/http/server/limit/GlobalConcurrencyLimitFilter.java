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

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.http.server.annotation.PreMatching;

import java.util.concurrent.CompletableFuture;

/**
 * Applies the global limit, {@code micronaut.server.concurrency-limits.global}, to every request,
 * before the route is matched.
 *
 * @since 5.4.0
 */
@ServerFilter(Filter.MATCH_ALL_PATTERN)
@Requires(property = ConcurrencyLimitConfiguration.PREFIX + "." + ConcurrencyLimit.GLOBAL + ".max-concurrent")
public final class GlobalConcurrencyLimitFilter implements Ordered {

    /**
     * The order of the filter.
     */
    public static final int ORDER = ServerFilterPhase.TRACING.after();

    private final ConcurrencyLimiterRegistry.Limit limit;

    /**
     * @param registry The limiters
     */
    @Internal
    GlobalConcurrencyLimitFilter(ConcurrencyLimiterRegistry registry) {
        this.limit = registry.getLimit(ConcurrencyLimit.GLOBAL);
    }

    /**
     * @param request The request
     * @param continuation The continuation
     * @return The response
     */
    @PreMatching
    @RequestFilter
    @Internal
    public CompletableFuture<HttpResponse<?>> limit(HttpRequest<?> request, FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
        return LimitedCall.proceed(limit, request, continuation);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
