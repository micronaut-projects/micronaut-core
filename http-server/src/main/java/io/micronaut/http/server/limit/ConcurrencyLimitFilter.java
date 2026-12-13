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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.http.filter.FilterContinuation;
import io.micronaut.http.filter.ServerFilterPhase;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.RouteInfo;

import java.util.concurrent.CompletableFuture;

/**
 * Applies the limit of the {@link ConcurrencyLimit} annotation of the matched route, unless the
 * limit is configured to run after security, see {@link ConcurrencyLimitConfiguration#getPosition()}.
 * It runs after the metrics and tracing filters, so that rejected requests are measured, and
 * before the session and security filters, so that a rejected request costs no authentication.
 *
 * @since 5.4.0
 */
@ServerFilter(Filter.MATCH_ALL_PATTERN)
@ConcurrencyLimit
public final class ConcurrencyLimitFilter implements Ordered {

    /**
     * The order of the filter.
     */
    public static final int ORDER = ServerFilterPhase.TRACING.after();

    private final ConcurrencyLimiterRegistry registry;

    /**
     * @param registry The limiters
     */
    @Internal
    ConcurrencyLimitFilter(ConcurrencyLimiterRegistry registry) {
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
        return limit(registry, ConcurrencyLimitConfiguration.Position.BEFORE_SECURITY, request, continuation);
    }

    /**
     * Apply the limit of the matched route if it runs at the given position.
     *
     * @param registry The limiters
     * @param position The position of the filter
     * @param request The request
     * @param continuation The continuation
     * @return The response
     */
    static CompletableFuture<HttpResponse<?>> limit(ConcurrencyLimiterRegistry registry,
                                                    ConcurrencyLimitConfiguration.Position position,
                                                    HttpRequest<?> request,
                                                    FilterContinuation<CompletableFuture<HttpResponse<?>>> continuation) {
        AnnotationMetadata metadata = RouteAttributes.getRouteInfo(request)
            .map(RouteInfo::getAnnotationMetadata)
            .orElse(AnnotationMetadata.EMPTY_METADATA);
        if (!metadata.hasStereotype(ConcurrencyLimit.class)) {
            // no route, e.g. a request that is answered with 404, or a route without a limit
            return continuation.proceed();
        }
        String name = metadata.stringValue(ConcurrencyLimit.class).orElse(ConcurrencyLimit.DEFAULT);
        if (ConcurrencyLimit.GLOBAL.equals(name)) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                "The global concurrency limit applies to every request and cannot be applied to a route"));
        }
        // a limit that is not configured fails the request in the first filter
        ConcurrencyLimiterRegistry.Limit limit = registry.getLimit(name);
        if (limit.position() != position) {
            return continuation.proceed();
        }
        return LimitedCall.proceed(limit, request, continuation);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
