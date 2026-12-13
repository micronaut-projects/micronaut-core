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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.filter.ServerFilterPhase;

import java.util.concurrent.CompletableFuture;

/**
 * Applies the limit of the {@link ConcurrencyLimit} annotation of the matched route if the limit
 * is configured to run after security, see {@link ConcurrencyLimitConfiguration.Position#AFTER_SECURITY}:
 * unauthenticated requests take no permit, and a {@link ConcurrencyLimitKeyResolver} can key the
 * limit by the authenticated user.
 *
 * @since 5.4.0
 */
@ServerFilter(Filter.MATCH_ALL_PATTERN)
@ConcurrencyLimit
public final class AfterSecurityConcurrencyLimitFilter implements Ordered {

    /**
     * The order of the filter.
     */
    public static final int ORDER = ServerFilterPhase.SECURITY.after();

    private final ConcurrencyLimiterRegistry registry;

    /**
     * @param registry The limiters
     */
    @Internal
    AfterSecurityConcurrencyLimitFilter(ConcurrencyLimiterRegistry registry) {
        this.registry = registry;
    }

    /**
     * @param request The request
     * @param continuation The continuation
     * @return The response
     */
    @RequestFilter
    @Internal
    public CompletableFuture<HttpResponse<?>> limit(HttpRequest<?> request, FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
        return ConcurrencyLimitFilter.limit(registry, ConcurrencyLimitConfiguration.Position.AFTER_SECURITY, request, continuation);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
